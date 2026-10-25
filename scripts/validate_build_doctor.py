#!/usr/bin/env python3
"""Check the standalone Lab build inputs, without claiming SDK/build availability."""
from pathlib import Path
import hashlib,json
r=Path(__file__).resolve().parents[1]
for name in ['gradlew','gradle/wrapper/gradle-wrapper.jar','gradle/wrapper/gradle-wrapper.properties','app/build.gradle.kts','cell-contract/build.gradle.kts','scripts/hearing_models.lock.json']:
 assert (r/name).is_file(), name
settings=(r/'settings.gradle.kts').read_text()
assert 'rootProject.name = "JarvisLab"' in settings
assert 'include(":app")' in settings and 'include(":cell-contract")' in settings
assert 'bootstrap' not in settings
assert 'distributionSha256Sum=' in (r/'gradle/wrapper/gradle-wrapper.properties').read_text()
lock=json.loads((r/'scripts/hearing_models.lock.json').read_text())
assert lock['runtime'] and lock['models']
for row in lock['runtime']+lock['models']:
 assert len(row['sha256'])==64
print('BUILD INPUTS: PASS; Gradle/SDK/native models require separate execution')
