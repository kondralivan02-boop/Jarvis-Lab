# Jarvis Lab — текущая передача, 25.10.2026

## Актуальная контрольная точка: собрана единая Lab v15 — 25.10.2026

**INSPECTED / IMPLEMENTED / HOST-TESTED / BUILT. DEVICE VERIFIED: NO.** Приоритет этого раздела выше исторических утверждений «Android BUILD BLOCKED» ниже. Работа сохранена только в `feature/localbrain-reviewed-torch-20261025`; `migration/standalone-lab-20261025`, остальные ветки, Work/Codex и GitHub Actions не затронуты.

**Реальное сборочное окружение:** восстановлен существующий persistent Vercel sandbox `jarvis-lab-android-build-20261025`. Оригинальный checkout `/vercel/Jarvis-Lab`, ephemeral `ceba8b61be497b82c2d45bc2829630a6fc054eed`, чистый, содержит сохранённую APK v14. Его дерево из 229 отслеживаемых файлов является подмножеством 535 файлов текущей GitHub ветки: исходные 229 совпали по Git blob, кроме четырёх Kotlin-файлов, изменённых в текущей feature ветке. Для проверки создан **отдельный рабочий каталог сборки, не отдельное Android-приложение**: `/vercel/Jarvis-Lab-validation`, куда перенесены точные blobs четырёх Kotlin-файлов и `app/build.gradle.kts` v15. Канонический полный checkout GitHub в этом окружении не воспроизведён; 306 отсутствующих файлов — преимущественно тесты, документация и скрипты. Это явно ограничивает область доказательств сборки.

**APK и совместимость:** `./gradlew --offline --no-daemon :app:compileDebugKotlin` PASS; `:app:assembleDebug` PASS (57 задач). `python3 scripts/validate_lab_variant.py`, `validate_voice_local_only.py`, `validate_security_contract.py`, `validate_shared_agent_runtime.py`, `validate_runtime_diagnostics.py`, `validate_confirmation_lifecycle.py` PASS. Обязательные локальные действия проверены JVM: local offline routes 91 PASS; wake/custom/STOP PASS; Local Brain boundary 82/82 PASS; Cognitive torch host 46/46 PASS; ConfirmationTicketGate 35/35 PASS. `git diff --check` PASS в checkout-оверлее.

Готовый APK `/vercel/Jarvis-Lab-validation/app/build/outputs/apk/debug/app-debug.apk`: SHA-256 `d848a0ded1ff581aa0bb3f54388e590155928bf58e21fab0320b906593ab83ee`, размер 131280392 байта, `io.jarvis.mobile.lab`, `versionCode=15`, `versionName=0.7.1-lab`. BuildConfig: `BUILD_REF=ceba8b61be497b82c2d45bc2829630a6fc054eed-dirty` (честная маркировка оверлея), `LOCAL_BRAIN_SHADOW_ENABLED=true`; реальная функция по-прежнему требует ручного переключателя и local_only. Текущая установленная v14: SHA-256 исходной APK `6a3f4281385489196eb8d5c89486362b43ad6906cd7aea0efdf741630562c295`. Сертификат обеих APK SHA-256 `4f90cea6c93b8ff98ec284c72a435f189f584ecb3783815d24b22658d2cef8ed`. `scripts/verify_lab_update.sh OLD NEW` PASS: package, signer совпадают и versionCode вырос с 14 до 15.

**Осталось:** реальное `DEVICE VERIFIED` на Samsung A52 (фонарик, STOP в нескольких местах, отказ незнакомых/вопросительных/отрицательных выражений, запрос подтверждения и отмена, lock screen, TTS/readback, CPU/PSS/энергопотребление). Полный тестовый пакет миграции/всех валидаторов не прогонялся, доступный Kotlin/JVM suite перечислен выше. Не выдавать host tests за Android-эффект. APK не опубликована в GitHub Releases или Google Drive, поскольку `docs/ARTIFACT_STORAGE_POLICY.md` требует отдельного согласования публикации после build/device gate. Ветки не сливать до принятия владельцем. Следующий инженерный шаг после устройства — расширение локального понимания целей через существующие связи, не добавление второго исполнителя.


## Текущий Lab-патч: подтверждаемое локальное предложение фонарика — 25.10.2026

**IMPLEMENTED, NOT BUILT, DEVICE UNVERIFIED.** Ветка `feature/localbrain-reviewed-torch-20261025` создана от `fix/local-question-intent-boundary-20261025` (в неё входит защита вопроса «Джарвис, включи фонарик?»). Активная базовая ветка `migration/standalone-lab-20261025` не изменялась; изменений других агентов не перезаписывали.

Цель: при локальном голосовом режиме и явном включении уже существующего Local Brain использовать INT8-модель только как источник **гипотезы** для фонарика. На существующем голосовом worker запрашивается проверка `CognitiveAndroidTorchObservation.inspectReadOnly` с действительной выборкой Android, затем `LocalBrainGoalAdapter.inspectHandoffReadOnly` и строгая сверка задачи, STOP-эпохи, opt-in поколения, блокировки экрана и точного `Action.SetFlashlight`. Модель не передаёт полномочий и не делает dispatch. Голосовой путь создаёт обязательный operation-bound `ConfirmationTicketGate`; только после отдельного подтверждения пользовательской речью штатные `AgentRuntime.confirm / AndroidOperationAuthority / ActionEngine` могут исполнить действие. При неизвестном смысле, недоступном observer, STOP, stale generation или отказе подтверждения остаётся BLOCKED. Рабочая APK остаётся одной; эксперимент не включён по умолчанию (build flag + ручной toggle).

Сопутствующее исправление: в local-only Lab подтверждение не требует облачной сессии; OwnerGate и AndroidOperationAuthority повторно проверяют native authority. Выключение Local Brain отзывает ожидающий ticket.

Проверки: 31/31 программных статических source-contract проверок непосредственно по считанным файлам GitHub — PASS. **Полный существующий Python/JVM runner и Kotlin/Gradle build НЕ ЗАПУСКАЛИСЬ; Android устройство НЕ ПРОВЕРЕНО.** Следующий этап: доступный checkout → `python3 scripts/validate_voice_local_only.py`, `bash scripts/test_voice_local_only.sh`, `bash scripts/test_voice_wake_phrase.sh`, `bash lab-research/local-brain/test-boundary.sh`, `bash scripts/test_cognitive_android_torch_jvm.sh`, `git diff --check`; затем сборка единой APK с подписанной совместимостью и фактическое испытание на A52. Не сливать ветку без проверок и принятия владельцем. Тестовые веса и синтетические наблюдения сами по себе не доказывают работоспособность на телефоне.


**Статус: PARTIAL — самостоятельные исходники и host-проверки подготовлены; Android build/signature/device заблокированы или не проверены.** Рабочий репозиторий kondralivan02-boop/Jarvis-Lab, ветка migration/standalone-lab-20261025. Точный текущий commit получать `git rev-parse HEAD`; исходное происхождение указано в docs/MIGRATION_20261025.md. Не считать этот документ свидетельством принятия основной версии.

## Аварийное сохранение поздних изменений, 25.10.2026

**INSPECTED / RECOVERED, без повторного исполнения тестов.** База GitHub: `343308dbba000dc566f6d16f5ba0b0dac9e09129`, 534 файла. Прежний каталог `/workspace/scratch/06dc6d920838/Jarvis-Lab` не подключён к текущей сессии. Поздние правки восстановлены в памяти по сохранённым командам этой сессии, поверх точной базы GitHub, без повторения миграции.

- Восстановлены четыре статических валидатора и `tests/python/test_migration_validator_regressions.py`. Сохранено также добавление `test_hearing_warmup.sh` в существующий host-preflight `scripts/build_lab.sh`.
- Регрессионный файл содержит 4 положительных и 10 отрицательных случаев. PASS — отчёт прежней сессии; текущая сессия Python/JVM не запускала. Добавленные условия сопоставлены с исходниками точной базы; отсутствие хвостовых пробелов проверено в памяти. Это не замена исполнению Python или `git diff --check`.
- Hearing warmup: метаданные прежней команды показывают exitCode=0, однако сам вывод и `recovery-hearing-warmup.log` недоступны. Результат оставлен **UNVERIFIED**.
- Android BUILD остаётся **BLOCKED**: services.gradle.org / нет SDK. APK/signature/device не проверены.
- Рабочий компьютер не использовался для восстановления правок. JarvisMobile, Actions, другие агенты, merge/rebase/reset/force push не затрагивались.

Следующий шаг в доступном окружении исполнения: запустить четыре валидатора, регрессионный файл и `git diff --check`, затем проверить сохранённый Hearing warmup лог или повторить warmup. Разделы ниже отражают базовый снимок до этих поздних исправлений.

## Что изменено

- Создана чистая независимая история, без старых веток/артефактов/workflows. Исторический JarvisMobile не изменён.
- Единственный Android product io.jarvis.mobile.lab; debug/release используют существующие Lab-реализации, versionCode 14. Kotlin namespace io.jarvis.mobile оставлен намеренно. Убраны Mobile stubs, bootstrap и отдельная diagnostics APK; диагностические Activity внутри Lab сохранены.
- Сохранены модель/веса/лицензии Local Brain, Hearing, CELL, единственные Runtime/Orchestrator/ActionEngine, Android permissions, authority, STOP и verification. Экспериментальные флаги OFF.
- Сопоставлены новые исследования 24–25 октября. Выбраны поздние STOP/shadow/taskflow/Core/continuity fixes и contract tests; исследовательский откат atomic L05 не перенесён. Android authority/ActionEngine/OwnerGate/confirmation/Orchestrator/L05 feature сохранены по исходным blob SHA.
- Stage C исторический исходник сохранён локальной фикстурой с прежним Git blob ee8a6ff8d9034970f7473bba5e86faa5324ab0d3; старый Git-репозиторий при сборке/тестах не нужен.
- Существующие build/packaging validators адаптированы под единственный продукт. Refresh JVM runner использует kotlinc из PATH вместо жёсткого Gradle-cache 2.2.10. LocalBrain boundary fixture использует действующий epoch плюс отдельно отвергает stale epoch; runtime не ослаблен.
- README, AGENTS, DEVELOPMENT_RULES, PROJECT_STATE и этот handoff пересозданы; архитектурные принципы, продуктовая цель и политика артефактов актуализированы. Один маршрут чтения, без новой системы памяти агентов.

## Фактически выполнено

Kotlin 1.9.0 / JDK 17.0.20. Восстановлен повреждённый compiler JAR из Maven с SHA-1 проверкой; инструменты/зависимости не коммитились. Полные команды, выходы, первые FAIL и последующие результаты, SHA-256 логов — docs/migration-checks.json.

| Команда/группа | Результат |
|---|---|
| scripts/test_cognitive_runtime_integration.sh | PASS, 65 checks (реальные Runtime/Orchestrator, Android/client fixtures) |
| scripts/test_stage_c_real_shadow_continuity_jvm.sh | PASS, pinned/current 16 JVM main |
| scripts/test_cognitive_goal_core_jvm.sh | PASS, включая mutable snapshots, immutability, bounds, provenance/time/model contracts |
| scripts/test_cognitive_task_continuity_jvm.sh | PASS, включая receipts/time/status/orphan/unknown-route |
| scripts/test_cognitive_attention_gate_jvm.sh | 32 PASS |
| scripts/test_cognitive_evidence_review_jvm.sh | PASS |
| scripts/test_cell_lab_integration.sh | PASS |
| scripts/test_android_operation_authority_host.sh | 21 PASS (host stub) |
| scripts/test_confirmation_ticket_gate.sh | 35/35 PASS |
| scripts/test_voice_wake_phrase.sh | PASS wake/custom/STOP |
| scripts/test_task_flow_coordinator_concurrent_jvm.sh | 245 assertions PASS |
| scripts/test_task_flow_epoch_split_jvm.sh | 640 assertions PASS |
| scripts/test_task_context_stop_publish_jvm.sh | 264 assertions PASS |
| scripts/test_localbrain_shadow_real_task_meaning_jvm.sh | 26/26 PASS |
| scripts/test_cognitive_android_torch_jvm.sh | PASS, Android fixture |
| lab-research/local-brain/test-kotlin.sh | PASS parity and Unicode veto (88/0) |
| lab-research/local-brain/test-boundary.sh | initial FAIL from hardcoded stale epoch; after fixture adaptation 82/82 PASS |
| python -m unittest discover -s lab-research/local-brain -p test_v2.py | 7 PASS |
| python -m unittest discover -s lab-research/speech-engine/tests | 15 PASS |
| scripts/test_camera_app_names.py | 18/18 PASS |
| scripts/test_lab_outside_action_overlay.py | 18/18 source + 13/13 policy PASS |
| scripts/test_lab_privacy_accessibility.py | 20/20 source + 10/10 privacy + 6/6 connection PASS |
| scripts/test_refresh_lifecycle.py | 23 PASS; initial cache blocker fixed in runner |
| scripts/test_voice_cancellation.py | source + JVM PASS: stop=9, normal=5, cancellation scenarios=5 |
| scripts/validate_*.py | 29 PASS / 4 FAIL, перечислены ниже |
| timeout 45 ./gradlew --no-daemon --offline :app:assembleDebug | BLOCKED before compilation: UnknownHostException services.gradle.org |

## Что осталось

1. Четыре статических валидатора не прошли: validate_agent_navigation (порядок проверки app/notification относительно старых parser-маркеров); validate_master_foundation_wiring (disconnect invalidation); validate_ui_contract (dictation ownership/start timeout); validate_voice_startup (ownerGate.canExecuteAndroidActions(current) assertion). Это реальные падения сохранённых проверок. Связанные MainActivity/voice/Orchestrator/native источники не менялись миграцией; это не основание ослаблять проверки или объявлять их ложными без анализа. Build preflight сохраняет voice_startup и останавливается до готового релиза.
2. Нет Android SDK и Gradle distribution; wrapper не разрешает services.gradle.org. Gradle BUILD SUCCESSFUL не получен, компиляция Android не проверена. Native Hearing .aar/модели ещё не загружены этой сборкой; lock и проверяемый loader сохранены.
3. APK не создана; package/version/signature APK и совместимость с фактически установленной Lab НЕ проверены. Исходный signer отсутствует. Не устанавливать новый debug поверх установленной Lab, не удалять данные. Оригинальный сертификат требуется вне Git. verify_lab_update.sh проверяет package, одинаковый сертификат и строго возрастающий versionCode.
4. Samsung A52 НЕ проверялся. Перед тестом включить JarvisAccessibilityService; нужны голос/STOP/permissions/readback и PSS/CPU/battery. Наличие JAR/fixture не доказывает реальный Android эффект.
5. Общая связность Hearing→Attention→смысл→действие и произвольная автономность остаются незавершёнными. Не начинать новую архитектуру в рамках миграции, не активировать CELL/веса/v9 автоматически.

Не запускались Actions и дополнительные агенты; старые main/ветки/артефакты не менялись, merge/rebase/reset/force push/установка APK не выполнялись. Следующий шаг — закрыть перечисленные проверки/окружение на этой точной ветке и получить проверенную подписанную сборку до принятия её владельцем.
