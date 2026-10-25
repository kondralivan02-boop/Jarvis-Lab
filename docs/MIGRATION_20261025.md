# Происхождение чистой миграции (25.10.2026)

Цель: самостоятельный приватный kondralivan02-boop/Jarvis-Lab, одна ветка migration/standalone-lab-20261025. README и новый начальный коммит не наследуют Git-историю Mobile. Старый JarvisMobile только читался; branches/tags/PR/workflows/артефакты не импортируются. Issue источника: https://github.com/kondralivan02-boop/JarvisMobile/issues/36 . Более новое явное задание владельца выбирает имя Jarvis-Lab вместо раннего JarvisLab.

## Основа и новые исследования

- Проверенный HEAD integration/lab-l05-l08-20261023: 2ce3f8326fb8c0d05a4751477a2aa5d71dcc6063. Это основа рабочих Android-функций, L05 и L08; исторический main не выбран.
- Последовательная исследовательская цепочка до experiment/lab-continuity-unresolved-route-boundary-20261025 @ 57e893c0a783f01118105f2340b5e27fe340b298: 57 commits ahead / 11 behind integration, общий предок b4151154a3d7b531e6ca635a03dbb49729839fd8. Имена/HEAD всех исследованных веток сохранены в migration-research-heads.json.
- Выбраны поздние изменения AgentRuntime, TaskFlowCoordinator, TaskContext, LocalBrainShadowObserver, CognitiveAndroidTorchObservation, GoalReasoningCore и TaskContinuityBridge с их contract tests/runners. Не включены флаги по умолчанию, не создан новый исполнитель.
- Конфликт: исследовательский CognitiveRuntimeFeature.finish теряет atomic L05 finalization. Сохранена интеграционная версия файла целиком; AgentCommandCancellation и Orchestrator из integration также сохранены. Автоматического merge/cherry-pick не было.
- Сохранены проверенные тесты L06/L07 из предыдущего сеанса: исходный локальный d3cdb461e6adbb1b1969c000ae01d8230deed625 (опубликованная эквивалентная файловая основа 31a71dab88b98138f42877d5ee5de5421b1352c5). У тестов сверены содержимое и новый JVM PASS.
- Собственные веса и Local Brain из интеграционной основы сохранены вместе с тестами/данными/лицензиями. Альтернативные weight/CELL/provider experiments не активируются и не объявляются общей работающей реализацией. Существующие разрешённые контракты CELL сохранены.
- Комбинированный патч v9 не применялся: недоступный локальный патч и старые отчёты не заменяют проверку текущих Git-исходников.

## Отбор и самостоятельная упаковка

Полный список baseline-файлов с исходным blob SHA и решением — migration-files.json. Сохраняются общие app/src/main, Lab app/src/lab, cell-contract, модели, licenses, необходимые lab-research, tests/fixtures и safety validators. Внутренний io.jarvis.mobile оставлен ради ссылок/imports и совместимости; это не отдельный продукт.

Исключены .github/workflows, bootstrap APK и его build scripts, artifacts/* и старые логи, исторические root checkpoints/handoff, старые docs вместо единого актуального набора. diagnosticsLab source set в основном состоял из повторных ссылок на Lab: отдельная упаковка удалена, существующие диагностические Activity сохранены в главной Lab manifest. Прежние debug/release содержали шесть stub-реализаций классов CognitiveRuntimeFeature/LocalBrainFeature/CellSettings; эти stubs исключены, обе сборки используют существующие реализации Lab. Рабочие main services, права Android и штатный ActionEngine сохранены.

Standalone defaultConfig: applicationId io.jarvis.mobile.lab, versionCode 14, namespace io.jarvis.mobile. applicationIdSuffix не используется. Сборки debug/release подключают Lab Java, модели, speech Kotlin и native Hearing dependency. Старые build entrypoints направлены в один build_lab.sh. Signing secrets/локальные конфиги не перенесены. Разрешения manifest сравнены с baseline без добавления или удаления.

Historical Stage C commit не перенесён в историю: его TaskContext blob ee8a6ff8d9034970f7473bba5e86faa5324ab0d3 хранится tests/fixtures/stage-c/TaskContext.pinned.kt, checksum сохраняется. Скрипт тестирует эту фикстуру и current, без сетевой/исторической Git-зависимости.

## Границы

Подробности проверок и блокеров — CODEX_HANDOFF.md. JVM/host не доказывает Android-сборку, подпись или устройство. Полноценная миграция ещё не принята как готовая APK. Совместимость фактически установленного signer/version не подтверждена; запрещены автоматическая переустановка/очистка данных.
