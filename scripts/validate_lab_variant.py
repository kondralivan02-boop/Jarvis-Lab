#!/usr/bin/env python3
"""Standalone Lab packaging; static checks are not APK/device verification."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
r=Path(__file__).resolve().parents[1]
b=(r/'app/build.gradle.kts').read_text()
assert re.findall(r'applicationId\s*=\s*"([^"]+)"', b)==['io.jarvis.mobile.lab']
assert 'applicationIdSuffix' not in b and 'diagnosticsLab' not in b
assert 'versionCode = 15' in b
assert 'namespace = "io.jarvis.mobile"' in b
assert 'java.srcDir("src/lab/java")' in b
assert 'kotlin.srcDir("src/lab/java")' in b
assert 'implementation(project(":cell-contract"))' in b
for field in ['TASK_FLOW_ENABLED','LOCAL_BRAIN_SHADOW_ENABLED','COGNITIVE_RUNTIME_ENABLED']:
 assert f'"{field}"' in b
assert '"OWNER_DEVICE_SHA256",' in b and '"OWNER_ACCOUNT_SHA256",' in b
assert not (r/'.github/workflows').exists()
assert not (r/'bootstrap').exists()
assert not (r/'app/src/diagnosticsLab').exists()
assert not (r/'app/src/debug/java').exists() and not (r/'app/src/release/java').exists()
manifest=ET.parse(r/'app/src/main/AndroidManifest.xml').getroot()
app=manifest.find('application'); android='{http://schemas.android.com/apk/res/android}'
assert any(x.get(android+'name')=='.lab.LabCognitiveDiagnosticActivity' for x in app.findall('activity'))
assert 'Jarvis Lab' in (r/'app/src/main/res/values/strings.xml').read_text()
assert (r/'app/src/lab/assets/local_brain/model-int8.bin').stat().st_size>0
print('STANDALONE LAB PACKAGING: PASS (static only; APK not built)')
