#!/usr/bin/env python3
"""Compile the actual ActionEngine name matcher on a host JVM; no Android launch."""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
compiler = shutil.which('kotlinc')
if compiler is None or shutil.which('java') is None:
    raise SystemExit('BLOCKED: kotlinc and java required')
engine = root / 'app/src/main/java/io/jarvis/mobile/agent/ActionEngine.kt'
source = engine.read_text(encoding='utf-8')
start = source.index('    private fun appNameMatches(')
end = source.index('    private fun openCalendar(', start)
method = source[start:end]
start = source.index('    private fun resolvePackage(')
end = source.index('    private fun actionTargetDescriptor(', start)
resolver = source[start:end]
with tempfile.TemporaryDirectory(prefix='jarvis-camera-names-') as temporary:
    temp = Path(temporary)
    host = temp / 'HostAppNameMatcher.kt'
    host.write_text('package io.jarvis.mobile.agent\nclass HostAppNameMatcher(private val labSecurityEnabled: Boolean, '
                    'private val context: HostContext = HostContext(emptyList())) {\n'
                    + method + resolver + '\nfun matches(label: String, query: String) = appNameMatches(label, query)\n'
                    + 'fun resolve(name: String) = resolvePackage(name)\n}\n', encoding='utf-8')
    policy = engine.with_name('CameraAppNamePolicy.kt')
    sources = [host, root / 'tests/kotlin/CameraAppNameTest.kt', root / 'tests/kotlin/CameraAppResolverHostStubs.kt']
    if policy.exists():
        sources.append(policy)
    jar = temp / 'camera-names.jar'
    subprocess.run([compiler, *map(str, sources), '-include-runtime', '-d', str(jar)], check=True)
    subprocess.run(['java', '-jar', str(jar)], check=True)
