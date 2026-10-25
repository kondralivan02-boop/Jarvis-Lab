# AGENTS.md — Jarvis Lab

Jarvis — ОДИН AI-агент с функциональными нейроноподобными связями. Cognitive Core — часть Jarvis. Собственные веса/Local Brain, Hearing, Attention, CELL, восприятие, действия и feedback должны развиваться как единый согласованный механизм; это цель архитектуры, не заявление о готовности всех связей.

## Перед работой

1. Прочитать DEVELOPMENT_RULES.md, docs/architecture/JARVIS_LAB_FOUNDATIONAL_NEURAL_LINK_PRINCIPLES.md, PROJECT_STATE.json и CODEX_HANDOFF.md.
2. Проверить repository remote, текущую ветку, HEAD, staged/unstaged/untracked, изменения и результаты других агентов. Сверять документы с исходниками и реальными тестами.
3. Исторические инструкции JarvisMobile не имеют приоритета над актуальным решением владельца Jarvis Lab. Активный репозиторий — kondralivan02-boop/Jarvis-Lab. Рабочая ветка миграции — migration/standalone-lab-20261025; основная версия требует принятия владельцем.

## Инварианты

- Один штатный Android-исполнитель. Не добавлять новые модули, команды, оркестраторы или инфраструктуру без доказанной необходимости.
- STOP, AndroidOperationAuthority/OwnerGate, Android permissions, lock-screen/sensitive UI, подтверждения и независимая проверка результата обязательны. Обычный Lab не привязан к облачному аккаунту/устройству; это не отменяет Android authority.
- Memory ≠ Permission; Context ≠ Command; History ≠ Current State; Intelligence ≠ Authority.
- Модель/память/исторический отчёт не подтверждают текущий эффект Android. Гипотеза, dispatch, readback и завершение — разные состояния.
- Work/Codex не запускаются ChatGPT самостоятельно: ChatGPT составляет задание, владелец передаёт исполнителю. Уже явно запущенная владельцем сессия выполняет своё задание; другие агентные сессии не запускать.
- GitHub Actions запрещены без отдельного разрешения владельца. Не выполнять merge/rebase/reset/force-push, не перезаписывать чужое. Старый JarvisMobile в рамках миграции только читать.
- Не включать экспериментальные флаги по умолчанию; не переносить непроверенные патчи автоматически.
- Каждый результат обозначать INSPECTED / IMPLEMENTED / TESTED / BUILT / DEVICE VERIFIED / UNVERIFIED. Не выдавать source/JVM/fixture за APK/device PASS.
- Изменения голоса, циклов и диагностики проверять на утечки, бюджеты, stale callbacks и работу после STOP; замеры A52 CPU/PSS/батареи отдельно.

## Проверки и сохранение

Минимум — git diff --check, относящиеся статические и JVM-тесты. Android build: bash scripts/build_lab.sh debug или release; подробности в README. Подписанное обновление проверять scripts/verify_lab_update.sh; не публиковать ключи и секреты. Перед устройством напомнить о JarvisAccessibilityService. Следовать docs/ARTIFACT_STORAGE_POLICY.md. Сохранять только собственную разрешённую ветку; не объявлять публикацию без проверки удалённого HEAD и файлов.
