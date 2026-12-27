# Sprig — roadmap

Оновлено: 2026-12-25. Реліз: 0.4 Preview (`versionCode=6`); попередні артефакти збережені окремо. Пакет: `com.ccs.sprig`.

Мета — самостійна Android-платформа для інспекції й авторизованого тестування вебзастосунків із функціональністю, порівнюваною з Burp Suite Professional. Це орієнтир розвитку, а не заява про поточний паритет чи сумісність із закритими API PortSwigger.

Реалізація та фактичні перевірки робочих змін 2026-11-28–29: [звіт](docs/DEVELOPMENT_2026_11_28.md). Пакування й перевірки 0.3: [release report](docs/RELEASE_0_3_PREVIEW.md); 0.2: [release report](docs/RELEASE_0_2_PREVIEW.md). Попередні звіти зберігають власні версії та факти.

Подальша робота з помилкою браузера, глобальним проксі, CA й доступністю IPv6: [окремий звіт](docs/BROWSER_NETWORK_2026_11_29.md).

## Правила плану

- `[x]` означає реалізовану можливість; перевірка на пристрої зазначається окремо.
- `[ ]` означає заплановане або не завершене. Пункт закривається лише разом із доказами перевірки.
- P0 — блокер стабільності/випуску; P1 — основні можливості; P2 — розширення; P3 — дослідження.
- Версії нижче — пропоновані етапи, без обіцянок календарних дат. Змінювати порядок можна за результатами вимірювань.
- Java для коду продукту, Groovy для Gradle; Kotlin і Compose не використовувати. NDK допустимий лише після обґрунтування вимірюваннями.

## Поточна база

- [x] Назва Sprig, namespace/applicationId `com.ccs.sprig`, нативний Material Design 3.
- [x] IPv4 VPN TCP/UDP, вибір застосунків, HTTPS MITM із локальним CA та перевіркою upstream TLS.
- [x] HTTP/1, HTTP/2, HTTP/3, Intercept, історія, Repeater, HAR, Decoder, Comparer.
- [x] WebSocket ws/wss через HTTP/1 Upgrade: text/binary, fragmentation, interception і replay.
- [x] Intruder: чотири режими, lazy payloads, processors, pacing, pause/resume/cancel, grep/extract, експорт.
- [x] Scanner: 16 категорій, query/header/form/JSON-string insertion, POST opt-in, evidence, звіти.
- [x] Власні Android OAST-клієнт і Java Collaborator server.
- [x] Обмежені черги/пам’ять, scoped cancellation, bounded DNS, R8 release.
- [x] Зафіксований результат 0.3.0: 164 тести, lint 0 errors / 56 warnings.
- [ ] Підтвердження VPN, release runtime та продуктивності на фізичних Android-пристроях.

Детальні факти й обмеження: [README](README.md), [validation](docs/VALIDATION.md), [архітектура](docs/ARCHITECTURE.md).

## Етап 0.4 — стабільність і вимірювана продуктивність · P0

**Статус: у роботі.** Реалізація почата 2026-11-15; [журнал і докази](docs/STAGE_0_4.md). Нумерація етапу 0.4 відокремлена від релізної версії 0.2; package не змінено. Підключений Pixel 7a API37 додано окремо; він не підміняє заплановану API/OEM matrix.

### Android і життєвий цикл

- [ ] Матриця Android API 26, 29, 33 і 36; щонайменше два OEM та пристрій із малим heap.
- [ ] Наскрізні HTTP/HTTPS/H2/H3/WS fixtures через справжній VpnService.
  - [x] Pixel7a/API37: HTTP/IPv4, 20 GET/binary POST +4 після Stop/Restart; незалежний fixture-client і перевірка capture bytes. [Device artifact](dist/stage04/pixel7a-vpn-latest.json).
  - [x] Pixel native direct-loopback: HTTP1, TLS/H2, QUIC/H3+wrong-hostname rejection, WS; це не їх VPN-path acceptance.
  - [x] Pixel7a/API37: п’ять циклів HTTPS/H2/H3/WSS через справжній VPN, 20/20 у R8 release-variant test fixture; явна тестова CA injection, не незмінений опублікований APK. [Звіт і межі](docs/DEVELOPMENT_2026_11_28.md).
  - [x] Android29 ARM64 emulator: native HTTP1/TLS-H2/QUIC-H3/WS + UI recreation; окремо GUI Keystore projects і SAF diagnostics.
  - [x] Pixel7a/API37, звичайний Brave: локальний HTTP 200; встановлення public CA за згодою користувача, HTTPS page render та успішний HTTP/2/TLS capture у normal R8 development build. Два послідовні APK, межі та виправлення IPv4-only Wi-Fi: [звіт](docs/BROWSER_NETWORK_2026_11_29.md).
  - [ ] Інші API/OEM, браузери, системна CA та Android IPv6 VPN acceptance.
- [ ] Release APK на пристрої: R8, QPACK resources, crypto providers, CA export/install.
  - [x] R8 build/signature/alignment/resources, Pixel cold launch і CA fingerprint loading. [Smoke](dist/stage04/pixel7a-r8-smoke.json).
  - [x] R8 test-variant device protocol runtime; виправлено Netty reflection names і QPACK Java9 resource loader після реальних failures.
  - [ ] Незмінений production release/browser runtime, системне встановлення CA та повна OEM matrix.
- [ ] Start/Stop/revoke, process death, background/foreground, rotation, notifications, інший VPN.
  - [x] Bounded/coalesced lifecycle queue, stale START/error ownership guards і шість regression fixtures; bounded UI queues з rejection feedback.
  - [x] Pixel короткий Start/Stop/Restart/Stop із повторною перевіркою трафіку; п’ять Activity launch/recreate.
  - [x] SM-T720/LineageOS 22 (API 35), R8 0.3 (debug-ключ): Start/Stop, 5 швидких циклів, відмова в системному VPN-діалозі, revoke у системних налаштуваннях, `am crash` і `force-stop` під час захоплення — VPN знімається, прямий інтернет працює. [Звіт](docs/PRODUCTION_READINESS.md#vpn-lifecycle-device-session-22-december-2026).
  - [x] Незакривне сповіщення «Захоплення активне» після аварії під час захоплення (системний запис FGS з `app=null`) прибирається під час наступного старту процесу — `StaleForegroundRecordTest`, повторна перевірка на SM-T720 (перезапуск і кнопка «Зупинити» в сповіщенні).
  - [ ] Повна device matrix усіх lifecycle сценаріїв (інший VPN, LMK process death, Doze, інші API/OEM).
- [ ] Wi-Fi/mobile handover, offline/reconnect, captive portal, помилки DNS і TLS.
  - [x] Coalesced physical-network/DNS lifecycle reconciliation, offline notification/TUN retention, no resurrection after Stop/revoke; deterministic regression tests.
  - [x] Діагностика effective Android HTTP proxy та видимий вибір VPN-застосунків; IPv6 address/route/DNS лише за доступного фізичного IPv6, без family bypass. Регресії конфігурації та перебудови: [звіт](docs/BROWSER_NETWORK_2026_11_29.md).
  - [x] SM-T720/API 35: Wi-Fi вимкнено під час захоплення — VPN утримується, проксі дає явний 502; після повернення Wi-Fi трафік через VPN відновлюється на новій мережі. [Звіт](docs/PRODUCTION_READINESS.md#vpn-lifecycle-device-session-22-december-2026).
  - [ ] Фізичні Wi-Fi↔mobile/captive-portal acceptance сценарії (планшет без SIM).
- [ ] Тривалий soak із паралельними capture, WebSocket та Intruder/Scanner.
  - [x] Ізольоване 300s host mixed навантаження: 9,438 HTTP successes/0 errors, WS+Intruder+Scanner, cleanup/zero reservations. Попередні failures збережено; це не device soak.
  - [ ] Тривалий Android VPN/OEM mixed soak.
- [ ] Перевірка великих шрифтів, клавіатури, landscape, TalkBack і планшетів.

### Продуктивність

- [x] Відтворюваний Java benchmark harness: host runtime/build/config/fixture, bounded mixed load, allocation comparison; Android runner і окремий fixture-app. Команди й межі: [BENCHMARKS](docs/BENCHMARKS.md), [Android](docs/ANDROID_QUALITY.md).
- [ ] Виміряти throughput, p50/p95 latency, CPU, RSS/heap, GC, кількість потоків/FD, UI jank і батарею.
  - [x] Host paced mixed60s та allocation comparison; Pixel короткі latency/throughput і CPU/RSS/PSS/heap/GC/thread/FD snapshots. [Значення та межі](docs/STAGE_0_4.md).
  - [x] Explicit bounded local diagnostics UI/SAF export; Android29 GUI measurement 9 samples/17.9s (idle, charging), без заяви про енергоефективність.
  - [ ] Репрезентативний Android steady-state, UI jank усіх workspaces, radio/battery без USB charging.
- [ ] Зафіксувати бюджети для малих/середніх/великих пристроїв на підставі baseline.
- [ ] Глобальний allocator/reservation для байтів між history, bodies, WS та інструментами.
  - [x] Спільний retained-memory budget: HTTP history, WS metadata/history/queues/intercept, Intruder config/results; contention/admission/cleanup tests. [Облік і прогалини](docs/MEMORY_BUDGET.md).
  - [ ] Transient protocol bodies/frame assembly, native/TLS buffers та зовнішні snapshots; виміряні device budgets.
- [ ] Перевірити backpressure й cleanup після timeout/cancel у всіх протоколах.
  - [x] JVM fixtures: shared admission/memory pressure, H2/H3 scoped cancellation/reuse, WS queue/hold cleanup, lifecycle generation races.
  - [ ] Усі device/protocol overload paths і тривалий mixed soak.
- [ ] Прибрати зайві копії/allocations лише після профілювання; додати regression benchmarks.
  - [x] Owned capture path + allocation benchmark: у host JVM 307.57 проти 65874.92 allocated bytes/record для двох тіл по32KiB (≈99.53% менше); це не вимірювання Android. [Артефакт](dist/stage04/store-allocation.json).
  - [ ] Повне профілювання Android transport/UI і наступні виміряні оптимізації.
- [ ] Переглянути 56 lint warnings, локалізувати рядки, пояснити залишені попередження.
  - [x] Перенести 45 dynamic-text місць у English/Ukrainian resources/plurals; localized navigation/WebSocket, виправлені plural candidates. [Review](docs/ANDROID_QUALITY.md).
  - [x] 0.1.1 Preview: English/Ukrainian UI resources для legacy dialogs, tools/settings, VPN notifications і 16 check-category labels/descriptions; version/about/source/feedback та first-launch beta notice. Evidence: [release report](docs/RELEASE_0_1_1_PREVIEW.md).
  - [ ] Локалізувати технічні core/finding descriptions у звітах і завершити remaining lint improvements.

**Критерій завершення:** опубліковані результати матриці й профілювання; немає відомих критичних втрат трафіку, ANR чи необмеженого росту ресурсів. Числові performance gates визначені за вимірюваннями, а не вигадані наперед.

## Етап 0.5 — мережевий рушій · P0/P1

- [ ] IPv6 TCP/UDP, IPv6 DNS, dual stack, IPv6-only/NAT64; явна політика unsupported packets.
  - [x] IPv6 codec/TCP/UDP/protected routing, DNS обох сімейств, bounded extension handling та явні відмови: [межі](docs/IPV6.md).
  - [ ] IPv6-only/NAT64, фізичний Android IPv6 acceptance і повна ICMPv6/fragment підтримка.
- [ ] IPv4 fragmentation/reassembly із byte/time/fragment limits.
- [ ] Connection pooling із розділенням origin, TLS identity, route, credentials і protocol settings.
  - [x] Обмежений forced HTTP/1.1 GET/HEAD pool без credentials, exact route/identity/request isolation та cancellation leases: [опис](docs/HTTP1_POOL.md).
  - [ ] Загальне повторне використання між шляхами/з credentials та H2/H3 session reuse.
- [ ] H2 multiplexing між запитами інструментів, fairness, GOAWAY draining і stream-local cancellation.
- [ ] TLS/QUIC resumption; 0-RTT лише окремим opt-in з контролем повторного виконання.
- [ ] Потокові bodies/spooling, streaming export, cancellation і backpressure без повного завантаження в heap.
  - [x] HAR Base64 експорт блоками без body-sized Base64 String; cancellation і збереження truncation/binary semantics.
  - [ ] Transport streaming/spooling та наскрізні великі тіла.
- [ ] SSE та довгі streaming responses з окремими idle/absolute deadlines.
- [ ] Brotli/gzip/deflate inspection із лімітами розпакування та збереженням оригіналу.
- [ ] Client TLS certificates із захищеним керуванням ключами.
- [ ] Тести certificate chains, hostname, ALPN, нестандартних портів і DNS failures.
- [ ] Диференційні/interoperability тести з незалежними H1/H2/H3 реалізаціями.
- [ ] Документована поведінка ECH, pinning, unsupported TLS та passthrough; не заявляти автоматичного обходу.

**Критерій завершення:** незалежні клієнти/сервери проходять protocol matrix; повторне використання з’єднань не змішує сесії, маршрути та сертифікати.

## Етап 0.6 — збереження проєктів і щоденна робота · P1

- [x] Проєкти в `Documents/Sprig/projects`, захищені паролем: явне створення, відкриття, перейменування, імпорт, експорт, видалення; старі внутрішні проєкти переносяться лише за дією користувача; архівування прибрано; [межі й формат](docs/PROJECTS.md).
- [ ] Версійована схема локального сховища та перевірені міграції.
  - [x] Schema v1, authenticated decode, відмова без зміни файлу для невідомої версії; попередніх project schemas немає.
  - [ ] Міграції при появі наступної версії схеми.
- [ ] Дискові квоти, retention, crash recovery, індекси, пагінація та фоновий пошук.
- [ ] Політика шифрування секретів із Android Keystore, explicit export/import і backup policy.
  - [x] Explicit local AES-GCM project save/open, Android Keystore key, no-backup storage, atomic replace, квоти й обробка пошкоджених файлів.
  - [x] Переносимий import/export `.sprig`: із паролем (PBKDF2-HMAC-SHA256 + AES-256-GCM) або без пароля після попередження; запам'ятовані ключі не переносяться, на іншому пристрої потрібен пароль. Evidence: `ProjectFoldersTest`, `ProjectsActivityTest`, планшет SM-T720 23.12.2026 ([VALIDATION](docs/VALIDATION.md#проєкти-в-документах)).
  - [ ] Зміна пароля проєкту без повторного збереження під новою назвою.
- [ ] Відновлення drafts/results після process death; network jobs не відновлювати автоматично без визначеної політики.
- [ ] Site map: host/path/method, параметри, content types, findings, scope include/exclude.
- [ ] Нотатки, tags, bookmarks, пошук у request/response, фільтри, збережені представлення.
- [ ] Repeater tabs, історія змін, request groups, comparison, binary/hex editor.
  - [x] До 8 вкладок, імена/закладки, до 8 revisions, response search і прив’язка асинхронної відповіді до вкладки.
  - [x] Raw-режим (HTTP/1.1 байти без нормалізації, HTTP/2 заголовки без валідації), збереження зміненого Host і паралельна група: один запис фінальних кадрів HTTP/2 (до 30) або last-byte sync HTTP/1.1 (до 8). Evidence: `RawReplayTest` (6 JVM-тестів на локальних fixtures), емулятор API 33 для HTTP/1.1; HTTP/2-шлях на пристрої й реальні цілі не перевірено. [Опис і межі](docs/RAW_REPEATER.md).
  - [ ] Групи з різних запитів понад 8 вкладок, послідовна відправка в одному з’єднанні, розширений comparison та binary/hex редактор.
- [ ] Match/replace rules із preview, порядком виконання, scope і можливістю вимкнення.
- [ ] Імпорт HAR/cURL, експорт відтворюваних запитів із redaction options.
  - [x] Bounded offline HAR/cURL import без виконання shell/network; явний redacted clipboard preview.
  - [ ] Повний file export відтворюваних запитів із конфігурованою redaction policy.

**Критерій завершення:** великий проєкт відкривається без завантаження всієї історії в RAM; відновлення/міграції/видалення перевірені fixtures.

## Етап 0.7 — WebSocket і Intruder · P1

### WebSocket

- [ ] `permessage-deflate`: negotiation, context takeover, fragmented compression, inflation limits.
  - [x] Реалізовано (0.3 Preview): обидва плечі, context takeover, фрагментовані стиснуті повідомлення, ліміт 1 MiB — JVM тести `PerMessageDeflateTest`, `WebSocketDeflateProxyTest`; [TOOLS](docs/TOOLS.md#websocket). Не перевірено з реальними браузерами/на пристрої; `client_max_window_bits` < 15 не пропонується.
- [ ] RFC 8441 extended CONNECT через H2 і RFC 9220 через H3.
- [ ] Message search/filter/export, напрямки, timestamps, annotations і connection details.
- [ ] Окремі правила interception/match/replace для сесій і напрямків.
  - [x] Правила заміни й фільтр interception за напрямком і RE2 (0.3 Preview) — `WebSocketRulesTest`. Правил для окремої сесії ще немає.
- [ ] Збережені ручні клієнти й керований reconnect без автоматичного повтору stateful messages.
- [ ] Великі повідомлення через spooling/streaming зі збереженням коректної UTF-8/framing семантики.

### Intruder

- [ ] Генератори: combinatorial strings, character ranges, dates, UUID, permutations і file-backed lists.
- [ ] Recursive/response-derived payloads із лімітами глибини та кількості.
- [ ] Умовні pipelines, payload deduplication, preview та per-position encoding.
- [ ] Resource pools, adaptive throttling/backoff, правила для 429/Retry-After.
  - [x] Opt-in global Retry-After cooldown для 429/503, максимум 60s, cancellation-aware; без автоматичного повтору state-changing запитів.
  - [ ] Adaptive rate inference та спільні іменовані resource pools.
- [x] Session rules, cookie jar, token extraction, macro hooks і оновлення CSRF (0.3 Preview) — JVM `SessionHandlingTest`, Robolectric `ToolDraftParsingTest`; [TOOLS](docs/TOOLS.md#session-handling). На пристрої не перевірено.
- [ ] Multiple configurations, persisted results, pause/checkpoint/resume без дублювання запитів.
- [ ] Розширений grep/extract, response comparison, clustering і result annotations.
- [ ] Планування запусків у межах foreground lifecycle; явні battery/network policies.
- [ ] Окремий експертний режим raw/malformed requests з чіткою сумісністю протоколів і fixture tests.

**Критерій завершення:** послідовності payloads детерміновані, відновлення не дублює виконане, session rules не переносять секрети між origin.

## Етап 0.8 — Scanner і авторизовані сесії · P1

### Crawl та авторизація

- [ ] Ізольований browser-assisted crawl із Java-керуванням, контрольованим JS runtime і origin boundaries.
- [ ] SPA navigation, forms, DOM links, API discovery й endpoint deduplication.
- [ ] Cookie jar, recorded login workflows, macros, session health і reauthentication.
  - [x] Ті самі session rules застосовуються до Scanner, Param Miner, discovery і Sequencer (0.3 Preview, JVM). Запис login workflow через браузер ще не реалізований: кроки беруться з history/Repeater.
- [ ] OpenAPI імпорт; XML, multipart, GraphQL і typed JSON insertion points.
  - [x] XML text/attribute, URL path і cookie insertion points (0.3 Preview) — `ExtendedChecksTest`. OpenAPI, multipart, GraphQL variables і typed JSON — ні.
- [ ] Crawl/audit окремими фазами; scan profiles, exclusions, checkpoints і incremental scans.

### Перевірки та якість результатів

- [ ] Розширювана Java check API із metadata, budgets, applicability й evidence contract.
  - [x] Декларативні custom checks `sprig-check-1` як дані, без завантаження коду (0.3 Preview) — `ExtendedChecksTest`. Java API для сторонніх checks не відкрито.
- [ ] Browser-confirmed reflected/stored/DOM XSS у контрольованих тестових сценаріях.
- [ ] Розширення injection/auth/access-control/request-handling checks із незалежними позитивними й негативними fixtures.
  - [x] 14 нових check ids (template errors, XSS context, NoSQL, XPath, LDAP, XXE, deserialization, JWT, GraphQL, path traversal, OS command, XXE file, два OOB) — JVM fixtures `ExtendedChecksTest`; [SCANNER](docs/SCANNER.md#checks-added-after-02-preview). Access-control checks і незалежний corpus для нових категорій — ні.
- [x] Розділити passive, low-impact active та state-changing checks; запускати відповідно до явного профілю — окремий перемикач **Intrusive checks** з підтвердженням, engine відмовляє без `allowIntrusiveChecks` (0.3 Preview, `ExtendedChecksTest`).
- [ ] Підтвердження blind findings через власний OAST, а не за HTTP-відповіддю на payload.
  - [x] Scanner корелює взаємодії з власного Collaborator за унікальним marker (0.3 Preview) — JVM тест із тестовим каналом. Перевірки з реально розгорнутим Collaborator немає.
- [ ] Baseline/control/retest, стабільність контенту, false-positive suppression із поясненнями.
- [ ] Дедуплікація findings між сторінками/запусками, issue lifecycle і ручне підтвердження.
  - [x] Stable fingerprints, dedup у запуску, manual review states, CWE/remediation у звітах.
  - [ ] Persisted issue lifecycle і дедуплікація між незалежними запусками.
- [ ] CWE/OWASP references, remediation, redacted reproduction steps, report templates.
- [ ] Зафіксований fixture corpus і метрики precision/recall за категоріями; не зводити якість до числа checks.

**Критерій завершення:** заявлені результати відтворюються з evidence; евристики не видаються за доведені exploit paths; coverage і false positives виміряні.

## Етап 0.9 — Collaborator і розширення · P1/P2

- [ ] Документоване VPS deployment, DNS delegation/glue, TLS renewal, service supervision і upgrades.
- [ ] End-to-end HTTP/HTTPS/DNS UDP/TCP/SMTP/STARTTLS/SMTPS перевірка на власному домені.
- [x] Автоматична прив’язка OAST token → scan/issue/request/insertion point у Scanner (0.3 Preview) — `ExtendedChecksTest` (`OobTracker`). Intruder такої прив’язки не має.
- [ ] Polling із backoff, expiration/revoke, deduplication, offline handling і контрольовані сповіщення.
- [ ] Server persistence, quotas, rate limits, abuse controls, redaction, cleanup та observability.
- [ ] Версійований API, client/server compatibility tests і migration policy.
- [ ] Java extension API для checks, payload sources/processors, editors та exporters. Завантаження стороннього коду не планується для Play-збірки; замість нього — декларативні custom checks.
- [ ] Модель довіри й дозволів extensions, resource quotas, crash isolation та compatibility versioning.
- [ ] Визначити межі сумісності з Burp extensions; не обіцяти виконання BApps без реалізованого compatibility layer.

**Критерій завершення:** реальні callback-події правильно корелюються, сесії ізольовані, extension failures не руйнують capture.

## Етап 1.0 — стабільний випуск · P0

- [ ] Формальна capability matrix Sprig ↔ цільові workflows Burp із позначенням supported/partial/unsupported.
- [ ] Закриті критичні дефекти; відтворюваний release checklist і підтримувана Android matrix.
- [ ] Власний production signing key поза репозиторієм, перевірка оновлення зі старої версії та rollback/data policy.
- [ ] CI: JVM/UI checks, lint, release build, dependency/security/license review, artifact hashes.
  - [x] Додано `.github/workflows/ci.yml` (тести, lint, debug і unsigned release, distZip, SHA-256) та `dependencyInventory`; локально ті самі Gradle-завдання пройшли 16.12.2026.
  - [x] Перший фактичний прогін на GitHub: [run 50947508268](https://github.com/MrmaderatorYT/Sprig/actions/runs/50947508268), `f714f17`, 22.12.2026, success.
  - [ ] Pin дій за SHA, security/license review у CI.
- [ ] SBOM, повні third-party notices, актуальні LGPL sources/relinking instructions.
- [ ] Перевірка permissions, backup/export, secret handling, logs і мережевої ізоляції.
  - [x] 0.1.2: source/dependency/DEX privacy audit, scoped local launcher picker, disable automatic downloadable emoji fonts, explicit capture disclosure and EN/UK privacy policy; regression fixtures. [Evidence and limits](docs/PRIVACY_AUDIT.md).
  - [ ] Device network observation and confirmation of Google Play re-review outcome.
- [ ] Українська/англійська локалізація, accessibility, onboarding і зрозумілі повідомлення unsupported features.
  - [x] 0.1.1 Preview: EN/UK інтерфейс і попередження відкритої бети з явним підтвердженням, добровільний feedback без автоматичних вкладень.
  - [ ] Повна accessibility/device matrix і технічні описи core findings.
- [ ] Керівництва користувача, приклади локальних fixtures, troubleshooting і політика підтримки.
- [ ] Канал розповсюдження та оновлень, release notes, integrity verification і crash reporting лише за explicit opt-in.

**Критерій завершення:** стабільність і заявлені workflows підтверджені доказами. Номер 1.0 сам по собі не означає повного паритету з Burp.

## Робота без root (0.3 Preview)

Докази й межі: [docs/PRODUCTION_READINESS.md](docs/PRODUCTION_READINESS.md), [docs/BROWSER.md](docs/BROWSER.md).

- [x] Вбудований браузер інспекції на System WebView через локальний проксі, довіра лише власному CA для точного хоста, без прямого fallback — JVM/Robolectric тести, одна сесія на емуляторі API 33 і одна на Pixel 7a (Android 17, debug).
- [x] Пасивний site map з лімітами; match/replace правила з перевіркою незмінності маршруту й TLS-ідентичності; розкодований перегляд gzip/deflate/brotli — JVM тести.
- [x] Завантаження сторінок у вбудованому браузері: черга замість відмов, повторне використання з'єднань у межах одного клієнта, один екран браузера — `BrowserTrafficTest`, `Http2ProxyTest`, замір на SM-T720 ([VALIDATION.md](docs/VALIDATION.md#оптимізація-вбудованого-браузера)).
- [ ] Потокова передача відповідей у браузер без повної буферизації; замір HTTPS/HTTP/2 на пристрої.
- [ ] Device/instrumented перевірка браузера (API 26–28, release build, process death, тривалі сесії, VPN + браузер одночасно, інші виробники).
- [ ] Вкладки, завантаження/вивантаження за явною дією, client certificates.
- [ ] Захист приватного ключа CA через Android Keystore з міграцією.
- [ ] Оновлення privacy-документів і Play Data Safety щодо локальних cookies/даних сайтів браузера.
  - [x] Документи в репозиторії: addendum у [PRIVACY_AUDIT](docs/PRIVACY_AUDIT.md), політика EN/UK `docs/privacy/privacy.html` (0.3 Preview), факти для форми в [PLAY_DATA_SAFETY_RESPONSE](docs/PLAY_DATA_SAFETY_RESPONSE.md). Лише аналіз коду, без захоплення пакетів на пристрої.
  - [x] Сторінку політики для 0.4 Preview опубліковано 27.12.2026 (гілка `play-demo`).
  - [ ] Перегляд відповідей Data safety у Play Console — дія власника.

## Інструменти тестування (0.3 Preview)

Межі, формати й перелік тестів: [docs/TOOLS.md](docs/TOOLS.md). Докази — JVM/Robolectric і одна device-сесія на планшеті (див. пункти нижче).

- [x] JWT editor, request smuggling builder і timing probe, DOM monitor у браузері, Param Miner — `JwtTest`, `SmugglingTest`, `ProductionWorkflowTest`, `ParamMinerTest`.
- [x] Sequencer (live capture або вставлені токени, символьний/бітовий аналіз, FIPS 140-2) — `SequencerTest`.
- [x] Comparer слів/рядків/байтів з Myers diff і межами — `ComparerTest`.
- [x] Content discovery із soft-404 calibration і пропуском state-changing імен — `ContentDiscoveryTest`.
- [x] CSRF PoC і clickjacking PoC — `PocTest`.
- [x] HTML (зміст, зведення) і XML звіти Scanner з екрануванням — `ExtendedChecksTest`.
- [x] Live journal проєкту для великої історії — `ProjectJournalTest`.
- [x] Device-сесія нових інструментів на планшеті Samsung SM-T720 (LineageOS 22 / Android 15, WebView 156) з локальною фікстурою; знайдені дефекти виправлено й повторно перевірено — [PRODUCTION_READINESS.md](docs/PRODUCTION_READINESS.md#device-session-21-december-2026).
- [ ] Device-перевірка на телефоні й з rotation, Intruder/parallel groups і HTML-звіту цього набору, OAST із реальним Collaborator, deflate з іншими браузерами, journal після process death.
- [ ] Перевірки server-side prototype pollution, access control і browser-confirmed XSS.

## Навігація й інтерфейс для початківців (0.4 Preview)

Структура екранів, межі й відомі обмеження: [docs/UI_NAVIGATION.md](docs/UI_NAVIGATION.md). Ця частина не змінює мережеве ядро.

- [x] Розділи Огляд · Ціль · Проксі (HTTP history, Intercept, WebSockets, Match and replace) · Repeater · Intruder · Scanner · Інструменти; власні палітра й гліфи Sprig — `NavigationLayoutTest`, `MainActivityTest`.
- [x] Телефон: нижня панель із 5 пунктів і ⚙ у верхній панелі; планшет/landscape ≥600 dp: rail із 7 пунктів і ⚙ у заголовку rail, також на екранах інструментів; перехід не завершує активні атаки — `NavigationLayoutTest`.
- [x] Планшет: історія й запит/відповідь поруч, Repeater request|response, Ціль site map|scope; дії «Надіслати в Repeater / Intruder / Scanner» прямо в запиті — `NavigationLayoutTest`.
- [x] Каталог інструментів за групами з поясненням «що робить / коли вживати / чи надсилає запити», кнопка «?» на екранах інструментів, чекліст «Перші кроки» за фактичним станом, порожні стани з кнопкою наступного кроку; EN/UK.
- [x] Планшет SM-T720: альбомна й портретна орієнтація, масштаб шрифту 1.3, клавіатура в історії; перехід браузер → історія → Repeater на локальній фікстурі — [VALIDATION.md](docs/VALIDATION.md#навігація-й-інтерфейс-для-початківців).
- [ ] Нова навігація з TalkBack і на телефоні (на пристрої).

## Дослідження після основних етапів · P2/P3

- [ ] WebTransport/gRPC/protobuf-aware editors, browser automation і додаткові API schemas.
- [ ] Desktop companion для великих проєктів без обов’язкової хмарної залежності.
- [ ] NDK лише для підтверджених CPU bottlenecks; спершу benchmark, потім prototype і порівняння з Java.
- [ ] За потреби окреме рішення щодо привілейованих/root workflows; не робити root обов’язковим для основного продукту.

## Залежності та порядок

`0.4 вимірювання → 0.5 transport → 0.6 storage → 0.7 advanced tools → 0.8 browser/session Scanner → 0.9 OAST/extensions → 1.0 release`.

Storage та session management потрібні для довгих/відновлюваних запусків. Browser crawl залежить від transport isolation і session rules. OAST correlation можна робити до повного browser Scanner. Нові transport features не повинні обходити admission, cancellation, scope чи TLS validation.

## Definition of done для кожного пункту

1. Реалізований і доступний користувачу сценарій, без placeholders чи прихованого fallback.
2. Перевірені success/error/cancel/overload paths і відповідні resource bounds.
3. Для мережевої зміни — локальні protocol fixtures та незалежний interop, де це потрібно.
4. Для Android behavior/performance — окремі device evidence; JVM не підміняє телефон.
5. Оновлені документація, відомі обмеження, roadmap checkbox і release notes.
6. Пройдені відповідні checks; production artifacts мають перевірений підпис і hashes.

## Ризики й відкриті рішення

| Ризик / рішення | Як вирішувати |
| --- | --- |
| Обсяг Burp значно більший за мобільний preview | Підтримувати capability matrix і перевіряти workflows поетапно |
| OEM crypto/VPN відмінності | Device matrix, capability preflight, явні помилки |
| Heap/батарея/радіо | Вимірювані budgets, fairness, spooling, профілювання |
| Секрети в історії та звітах | Keystore, retention, redaction, explicit exports |
| Active checks змінюють стан | Явні profiles/opt-in, fixture coverage, точний scope |
| LGPL та native dependencies | Provenance, sources/notices/relinking, review перед новою залежністю |
| Persisted jobs після process death | Визначити checkpoint/idempotency policy до автоматичного resume |
| Browser runtime та extensions | Окремо оцінити ізоляцію, footprint, API і lifecycle |

План переглядати після кожного milestone. Не закривати checkbox на підставі лише компіляції чи існування класу.
