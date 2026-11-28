# API backend

Актуальная инструкция с curl и правилами mobile:
[docs/api/README.md](https://github.com/study-ai-assistant/backend/blob/main/docs/api/README.md).
Формальная схема: [openapi.yaml](https://github.com/study-ai-assistant/backend/blob/main/docs/api/openapi.yaml).

| Запрос | Действие |
|---|---|
| GET /health | Проверка связи без ключа LLM |
| GET /actuator/health | Техническая проверка |
| GET /api/v1/modes | Пять режимов без ключа |
| POST /api/v1/text/process | JSON с text и mode |
| POST /api/v1/materials/process | multipart с одним file и mode |

Все пять режимов доступны для JSON, TXT, PDF, DOC и DOCX. TXT поддерживает UTF-8 (с BOM и без)
и Windows-1251; лимит файла 10 МиБ, запроса 30 МиБ, текста 10000 Unicode-кодовых точек.
Пустые данные / неверный режим — 400, превышение лимита — 413,
другое расширение — 415, ошибка или таймаут LLM — 502.
DOC и DOCX поддерживаются, OCR не реализован. Файлы не сохраняются в постоянном хранилище.

```bash
curl -i --max-time 90 http://localhost:8080/api/v1/materials/process \
  -F 'file=@lecture.txt;type=text/plain' \
  -F 'mode=DETAILED_SUMMARY'
```

Не задавайте общий Content-Type вручную: multipart boundary формирует клиент.
Результат: JSON с mode и result. Ключ провайдера мобильному приложению не передаётся.

## PDF

На `/api/v1/materials/process` можно отправить PDF в том же поле file.
Нужен текстовый слой; поддерживается русский текст и несколько страниц.
Расширение сверяется с содержимым. По умолчанию: 10 МиБ, 50 страниц, 10000 символов;
превышение — 413. Скан, защита паролем и повреждение — 422, таймаут разбора (10 секунд по умолчанию) — 504.
Примеры запросов и ошибок — в docs/api/README.md и openapi.yaml.

Число страниц и время задаются PDF_MAX_PAGES и PDF_TIMEOUT; одновременно
работают до PDF_MAX_CONCURRENT процессов (по умолчанию два). Занятые слоты — 503.
После ошибки процесса или таймаута временные файлы удаляются.

## Длинные материалы

POST /api/v1/jobs/text принимает JSON text/mode, POST /api/v1/jobs/materials —
один TXT/PDF/DOC/DOCX в file и mode. До 24000 символов, 10000 токенов и 6 частей.
После 202 опрашивайте Location раз в 3 секунды: GET /api/v1/jobs/{id}.
Статусы QUEUED/RUNNING/SUCCEEDED/FAILED; completedParts/totalParts показывают
прогресс, stage=MERGE — объединение. result доступен только при SUCCEEDED,
ошибка находится в error при FAILED. Готовая запись хранится час, затем 404;
перезапуск также удаляет задания. Короткий материал направляйте в прежние
синхронные маршруты. Файл проверяется и извлекается до приёма задания.
Лимиты дают 413, заполненная очередь 503, неизвестное/удалённое задание 404.
Примеры и поля ошибок: docs/api/README.md и docs/api/openapi.yaml.

Контракт подготовлен для проверки mobile. Одобрение Глеба ещё требуется.

## Word

DOC и DOCX принимаются на обоих файловых маршрутах с полями `file` и `mode`.
[Примеры, ограничения и настройки](../api/WORD.md).
