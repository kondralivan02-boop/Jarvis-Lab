# Jarvis Lab

Самостоятельный Android-проект единого AI-агента. Jarvis связывает пользовательскую цель, слух, внимание, локальные гипотезы, контекст задачи, разрешённые Android-действия и проверку результата. Cognitive Core — функциональная часть Jarvis, не отдельный ИИ. Проект не является официальным приложением OpenAI.

## Что есть в исходниках

- Один `AgentRuntime` / `AgentOrchestrator` и штатный `ActionEngine`; локальные быстрые пути и необязательное облачное планирование.
- Hearing: существующий локальный ASR/VAD, Android voice/TTS, ограниченные жизненные циклы и STOP.
- Android permissions, защита чувствительного UI, подтверждения, cancellation epochs, `CompletionVerifier`, `TaskEvidenceLedger`.
- Local Brain: сохранены компактная модель, веса, лицензии и исследовательские тесты. Shadow-гипотезы не выдают разрешений.
- Cognitive Core, Attention, continuity/ownership и feedback: ограниченные Lab-контракты; единый живой путь произвольной речи до автономного решения ещё не доказан.
- CELL и bridge: сохранены, память не является источником команд или разрешений.

Экспериментальные `JARVIS_LAB_TASK_FLOW_ENABLED`, `JARVIS_LAB_LOCAL_BRAIN_SHADOW_ENABLED`, `JARVIS_LAB_COGNITIVE_RUNTIME_ENABLED` по умолчанию OFF. Миграция не включает их автоматически. OpenAI остаётся существующим опциональным облачным инструментом; универсальные сменяемые провайдеры и полная локальная автономность не заявляются реализованными.

## Android-сборка

JDK 17, Gradle 9.6.0 / AGP 9.4.1, SDK 37, minSdk 26. Требуется Python 3.11+ для загрузчика Hearing. `bash .devcontainer/setup-android.sh` подготавливает SDK при доступной сети; `scripts/hearing_models.lock.json` фиксирует хеши внешних native/model зависимостей. `prepare_hearing_models.py` проверяет их перед сборкой, приложение не загружает модели скрыто во время работы.

Выпускаемый applicationId всех вариантов: **`io.jarvis.mobile.lab`**; namespace Kotlin оставлен `io.jarvis.mobile`. `debug` и `release` собирают существующие Lab-исходники, CELL и Hearing. Отдельных Mobile, bootstrap и diagnostics APK нет. Диагностические Activity доступны внутри Lab. Исходники Lab намеренно остаются в `app/src/lab/java` и подключаются в общий source set.

```bash
bash scripts/build_lab.sh debug
bash scripts/build_lab.sh release
```

`versionCode=15` — обновление рабочего Lab 14; совместимость сертификата и версии проверять до установки. Debug подписывается локальным debug-сертификатом и **не является автоматически совместимым обновлением** установленной Lab. Release требует сохранённого владельцем исходного сертификата/подписи вне репозитория. Проверка перед установкой: `bash scripts/verify_lab_update.sh OLD_LAB.apk NEW_LAB.apk` (package, сертификат и рост versionCode). Ни удаление приложения, ни установка не автоматизированы. Пользовательские данные не мигрируются и не очищаются.

## Степень подтверждения

Эта ветка — кандидат чистой миграции, не готовая проверенная APK. Фактические команды, результаты и блокеры перечислены в [handoff](CODEX_HANDOFF.md). В текущей среде Android-сборка остановилась до компиляции: `UnknownHostException: services.gradle.org`; SDK отсутствует. Подпись, совместимость обновления и Samsung A52 **UNVERIFIED**.

Перед испытанием на Samsung A52 Android 14 включить `JarvisAccessibilityService`, проверить фактические разрешения и сохранить build ref. JVM/fixture PASS не означает подтверждение эффекта на устройстве.

## Документация

Начало работы: [AGENTS.md](AGENTS.md) → [DEVELOPMENT_RULES.md](DEVELOPMENT_RULES.md) → [архитектурные принципы](docs/architecture/JARVIS_LAB_FOUNDATIONAL_NEURAL_LINK_PRINCIPLES.md) → [PROJECT_STATE.json](PROJECT_STATE.json) → [CODEX_HANDOFF.md](CODEX_HANDOFF.md).

[Направление продукта](docs/JARVIS_LAB_PRODUCT_DIRECTION.md), [происхождение и отбор](docs/MIGRATION_20261025.md), [политика артефактов](docs/ARTIFACT_STORAGE_POLICY.md). Исторический JarvisMobile используется только как ссылка на происхождение, не как build/runtime dependency.
