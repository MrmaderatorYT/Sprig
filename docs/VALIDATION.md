# Перевірки Sprig

Зміни 0.3 Preview (браузер інспекції, site map, match/replace, розкодований перегляд тіл, CI) і їхні фактичні перевірки від 16.12.2026 — 334 JVM/Robolectric тести без помилок і пропусків (253 core, 3 oast, 6 collaborator-server, 72 app), lint 0 errors / 25 warnings, сесії на емуляторі API 33 і одна на Pixel 7a (Android 17, debug-збірка), без матриці пристроїв; raw-режим Repeater і паралельні групи перевірено JVM-fixtures та на емуляторі лише через HTTP/1.1: [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md).

Інструменти тестування після 0.2 Preview (JWT, smuggling, DOM monitor, Param Miner, Sequencer, Comparer, session rules, discovery, PoC, нові Scanner checks, WebSocket deflate/rules, live journal) і фактичні перевірки від 21.12.2026: core 312, app 87 JVM/Robolectric тестів без помилок, lint 0 errors / 25 warnings. Того ж дня — сесія на планшеті Samsung SM-T720 (Android 15, WebView 156) з локальною фікстурою. Вона знайшла 7 дефектів; їх виправлено й повторно перевірено на пристрої. Звіт — [TOOLS.md](TOOLS.md), [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md#device-session-21-december-2026).

Робочі зміни після 0.1.2 і їхні фактичні перевірки: [DEVELOPMENT_2026_11_28.md](DEVELOPMENT_2026_11_28.md).

Подальше відтворення помилки браузера, налаштування CA й виправлення VPN address-family: [BROWSER_NETWORK_2026_11_29.md](BROWSER_NETWORK_2026_11_29.md).

Поточний звіт пакування та перевірок 0.4 Preview (25.12.2026, versionCode 6): [RELEASE_0_4_PREVIEW.md](RELEASE_0_4_PREVIEW.md). Попередні: 0.3 Preview: [RELEASE_0_3_PREVIEW.md](RELEASE_0_3_PREVIEW.md); 0.2 Preview: [RELEASE_0_2_PREVIEW.md](RELEASE_0_2_PREVIEW.md).

CI на GitHub уперше пройшов 22.12.2026: [run 50947508268](https://github.com/MrmaderatorYT/Sprig/actions/runs/50947508268) на `f714f17`, success. Privacy-перевірка DEX локальної R8-збірки 0.3 і опис сховищ браузера та інструментів: [PRIVACY_AUDIT.md](PRIVACY_AUDIT.md#addendum--03-preview-browser-and-tool-storage-22-december-2026).

Сесія VPN lifecycle 22.12.2026 на Samsung SM-T720 (LineageOS 22, API 35) з R8-збіркою 0.3, підписаною debug-ключем (не опублікований артефакт): старт, стоп, цикли, відмова в згоді, revoke, Wi-Fi off/on, crash і force-stop — VPN знімається, прямий інтернет працює. Знайдено дефект: після аварії залишалося незакривне сповіщення про активне захоплення; виправлено (`StaleForegroundRecordTest`, app 91/0/0/0, lint 0 errors / 25 warnings) і повторно перевірено на тому ж планшеті. Звіт: [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md#vpn-lifecycle-device-session-22-december-2026).

Після релізу 0.4 Preview (27.12.2026) у `main` перенесено виправлення застарілого сповіщення про захоплення; в опублікованому APK 0.4 його немає. Локально на macOS, JDK 17: core 330, oast 3, collaborator-server 6, app 129 тестів, 0 помилок і пропусків; lint 0 errors / 24 warnings; `assembleDebug` і `assembleRelease` (R8, без підпису) зібралися. На пристрої виправлення перевірено лише в збірці 0.3, після перенесення на 0.4 — ні.

CI на `a870d50` ([run 51717478975](https://github.com/MrmaderatorYT/Sprig/actions/runs/51717478975)) впав на `MainActivityTest.liveHistoryRendersCapturedExchange`: тест не чекав фонового потоку, який фільтрує історію. Тепер він чекає появи запису до 20 с. Файли Robolectric у CI кешуються.

Історичні перевірки релізу0.1.2 Preview: [RELEASE_0_1_2_PREVIEW.md](RELEASE_0_1_2_PREVIEW.md). Попередні0.1.1: [RELEASE_0_1_1_PREVIEW.md](RELEASE_0_1_1_PREVIEW.md).

Нова навігація (0.4 Preview): [нижче](#навігація-й-інтерфейс-для-початківців), опис — [UI_NAVIGATION.md](UI_NAVIGATION.md).

Проєкти в Documents/Sprig/projects (0.4 Preview): [нижче](#проєкти-в-документах), опис — [PROJECTS.md](PROJECTS.md).

Оптимізація вбудованого браузера (0.4 Preview): [нижче](#оптимізація-вбудованого-браузера), опис — [BROWSER.md](BROWSER.md).

## Оптимізація вбудованого браузера

Та сама робоча гілка, 23.12.2026, увійшла в 0.4 Preview; опис меж — [BROWSER.md](BROWSER.md). Змінено `core` (`ProxyServer`, новий `UpstreamSession`, `Http2Connection`, `HttpCodec`, `CertificateAuthority`) і відкриття браузера в `app`.

Замір: Samsung SM-T720 (Android 15, WebView 156), debug APK, локальна сторінка на Mac через `adb reverse`: 40 SVG по 10 КБ. Сервер додає 120 мс до першого запиту кожного нового з'єднання і 40 мс до кожного запиту. Час — `performance.now()` сторінки, коли всі картинки завершилися.

| Збірка | Завантажено з 40 | Час | З'єднань до сервера / запитів |
| --- | --- | --- | --- |
| До змін, 5 завантажень | 7–8, решту проксі відхилив | 679–730 мс (сторінка неповна, з часом нижче не порівнювати) | 9–10 / 9–10 |
| Після, перше завантаження | 40 | 1082 мс | 6 / 43 |
| Після, наступні 4 | 40 | 818–833 мс | 5 / 42 |

Ще один замір до змін (4 з 40) відкинуто: тоді на планшеті працювали чужі тести.

- Повторне відкриття браузера: до змін 5 екранів і 5 WebView у процесі; після — 1 і 1, сторінка лишається без перезавантаження.
- CI 23.12.2026, [run 51414760103](https://github.com/MrmaderatorYT/Sprig/actions/runs/51414760103) на `6ebc173`, success: core 325, oast 3, collaborator-server 6, app 114 тестів, 0 помилок і пропусків; lint 0 errors / 24 warnings; release-збірка з R8 (без підпису) і пакет сервера зібралися.
- Нові тести: `BrowserTrafficTest` (10: черга замість відмов, ізоляція й повторне використання з'єднань, закрите з'єднання, відсутність повтору POST, черга Intercept, межа тіл запитів, місце для нового клієнта, закриття без втрати прийнятого запиту), 3 у `Http2ProxyTest` (паралельні потоки понад ліміт, вікно 1 МіБ, GOAWAY), 1 у `ProductionWorkflowTest`.
- Перегляд коду перед комітом знайшов дві помилки, що виникають, коли до проксі одночасно під'єднано понад 32 клієнтські з'єднання (браузер і застосунки через VPN разом). Обидві відтворено тестами до виправлення:
  - з'єднання закривалося, щойно на ньому прийшов новий запит: сервер його виконував, а клієнт бачив обрив і міг надіслати ще раз, зокрема POST;
  - новий клієнт чекав до 5 с, якщо в момент його підключення жодне з'єднання ще не було вільним.
- Замір у таблиці зроблено до цих двох виправлень і не повторено: планшет був зайнятий іншою роботою. Тестова сторінка відкривала 5–6 з'єднань із 32 дозволених, тож виправлений код на ній не мав спрацювати.
- Не виміряно на пристрої: HTTPS і HTTP/2 (перевірено лише JVM-тестами), виграш від завчасного ключа сертифіката, реальні сайти, VPN-захоплення з новими межами, release-збірка.

## Байти запиту з редакторів

Робоча гілка від `23516ee`, 24.12.2026, увійшла в 0.4 Preview. Виправлено чотири дефекти, через які інструменти псували тіло запиту; поведінку описано в [TOOLS.md](TOOLS.md#from-editor-text-to-bytes).

- JVM/Robolectric, усі модулі: core 330, oast 3, collaborator-server 6, app 125 тестів, 0 падінь і пропусків; lint 0 errors, 24 warnings; `assembleDebug` успішний.
- До виправлення нові тести відтворили всі чотири дефекти, а також зміну бінарного тіла в raw-режимі Repeater: кожен окремий LF ставав CRLF.
- `RequestBytesTest` (11) порівнює байти, які отримав локальний сервер: Repeater в обох режимах, перехоплений запит через справжній проксі, Param Miner, Sequencer, макроси з History і Repeater, повтор із payload. Тіло multipart містить усі 256 значень байта. Там само перевірено PoC, раніше збережене правило й поведінку редактора.
- `RequestTextTest` (4) перевіряє перетворення тексту на байти, зокрема на 20 000 випадкових послідовностей; `PocTest` має новий тест multipart.
- Планшет Samsung SM-T720 (Android 15), debug-збірка з окремим applicationId, локальний сервер через `adb reverse`. У Repeater екранною клавіатурою HeliBoard набрано рядки, Enter, Backspace після Enter, `€`, `π` і текст у кінці рядка. Сервер отримав `a CRLF bc€π` із `Content-Length: 10`, потім `ad CRLF bc€π` з `11`.
- Не перевірено на пристрої: набір саме кирилиці (`€` і `π` ідуть тим самим шляхом), перехоплення, Param Miner, Sequencer, макроси, PoC, інші клавіатури, release-збірка з R8.

## Навігація й інтерфейс для початківців

Робоча гілка `worktree-ui-beginner-ia` від `f714f17`, 23.12.2026, увійшла в 0.4 Preview; опис змін — [UI_NAVIGATION.md](UI_NAVIGATION.md). JDK17 (Homebrew `openjdk@17`), Gradle Wrapper. Змінено лише модуль `app`; `core`, `oast` і `collaborator-server` не змінювалися, їхні тести в цьому проході не перезапускалися.

| Перевірка | Результат |
| --- | --- |
| `./gradlew :app:testDebugUnitTest` | 95 тестів, 0 помилок і пропусків. З них 70 UI-тестів Robolectric API28, серед них 8 нових у `NavigationLayoutTest` |
| `./gradlew :app:assembleDebug` | успішно; `com.ccs.sprig`, versionCode 5, `0.3 Preview`, підпис Android Debug, 14,0 MB |
| `./gradlew :app:lintDebug` | 0 errors, 25 warnings; жодного попередження в `MainActivity` чи `SprigNavigation`. Два `SetTextI18n` і одне `NotifyDataSetChanged` перейшли разом із кодом із `SiteMapActivity` у `SiteMapPanel` |

`NavigationLayoutTest` перевіряє: 5 пунктів нижньої панелі й ⚙ розміром 48 dp на телефоні; rail із 7 пунктів і ⚙ у заголовку на планшеті 1280×800 dp; повернення до пункту, вибраного перед «Налаштуваннями»; rail на екрані Intruder і перехід у «Проксі» через `REORDER_TO_FRONT` без завершення екрана; передачу start-inset лише rail; ширину rail для українських підписів при масштабі шрифту 1.3; тексти каталогу EN/UK та оголошення його екранів у маніфесті; історію з панеллю запиту поруч і «Надіслати в Repeater»; одноразове застосування destination extra і відновлення збереженої сторінки після recreation. Наявні UI-тести оновлено під нові ідентифікатори навігації.

Пристрій: Samsung SM-T720 (LineageOS 22 / Android 15, WebView 156, українська локаль), 23.12.2026. Debug APK встановлено через `adb install -r` поверх 0.3 Preview без видалення; дані застосунку збережено. VPN-захоплення не вмикалося. Трафік ішов лише на локальну фікстуру на Mac через `adb reverse` (127.0.0.1:8765); інших цілей не було.

- Альбомна орієнтація, 1280×800 dp: rail із 7 пунктів і ⚙; «Огляд» у дві колонки; вбудований браузер відкривається з кроку 1 чекліста, а rail із браузера веде в «Проксі» з 5 захопленими запитами; запит і відповідь поруч зі списком; «Надіслати в Repeater» відкриває Repeater (запит | відповідь), запит до фікстури повернув 200; «Ціль» показує site map і scope поруч; каталог «Інструменти» у три колонки; Intruder має rail, а «?» показує пояснення.
- Портретна орієнтація, 800×1280 dp: rail лишається; історія займає одну колонку, бо вміст вужчий за 700 dp, і запит відкривається в діалозі з тими самими діями.
- Клавіатура: після фокусу в пошуку історії поле й список лишаються над клавіатурою.
- Масштаб шрифту 1.3 в обох орієнтаціях: rail розширюється під «Інструменти»; текст карток і чекліста переноситься без обрізання. Після перевірки повернуто 1.0 і автоповорот.
- Знайдено й виправлено на пристрої: підпис «Інструменти» займав усю ширину 80 dp rail, а шестерня в заголовку стояла не по центру.
- Не перевірено: TalkBack; телефонна розкладка на пристрої (Pixel 7a не використовувався, телефон покрито лише Robolectric).
- Пізніше того ж дня за відгуком користувача:
  - З Intruder і Scanner прибрано кнопку «Закрити», коли є rail; на телефоні вона лишається.
  - Переходи між розділами тепер без анімації вікна.
  - Перевірка: `NavigationLayoutTest` 10 тестів (2 нові). Після цих змін `:app:testDebugUnitTest :app:lintDebug` дає 111 тестів без помилок (74 UI), lint 0 errors / 24 warnings.
  - На SM-T720 (API 35) записано `screenrecord` старої й нової збірки та пораховано зміну кадрів кожні 1/60 с:
    - стара збірка: перехід Огляд → Intruder і Intruder → Проксі тривав 330–420 мс, 20–25 кадрів поступової зміни;
    - нова збірка: обидва переходи й два натискання «Назад» змінюють екран за один-два записані кадри, без поступового переходу; далі лишаються тільки дрібні зміни індикатора rail.
  - Не перевірено: анімацію запуску з домашнього екрана; Android 8–13.

## Проєкти в Документах

Та сама робоча гілка, 23.12.2026, увійшла в 0.4 Preview; опис — [PROJECTS.md](PROJECTS.md). Змінено лише модуль `app`: нові `ProjectFile`, `ProjectFolders`, `KeyVault`, перероблений `ProjectsActivity`, метод копіювання журналу в `ProjectJournal`, дозвіл `WRITE_EXTERNAL_STORAGE` лише до API 29. `core`, `oast` і `collaborator-server` не змінювалися й не перезапускалися.

| Перевірка | Результат |
| --- | --- |
| `./gradlew :app:testDebugUnitTest` | 109 тестів, 0 помилок і пропусків; 72 UI-тести Robolectric API28. Нові: `ProjectFoldersTest` (12), `ProjectsActivityTest` переписано (3). `ProjectJournalTest` (4) і `ProjectRepositoryTest` (6) проходять |
| `./gradlew :app:assembleDebug` | успішно; `com.ccs.sprig`, versionCode 5, `0.3 Preview`, підпис Android Debug |
| `./gradlew :app:lintDebug` | 0 errors, 24 warnings; нових попереджень немає, одне старе `NotifyDataSetChanged` у `ProjectsActivity` зникло |

Пристрій: Samsung SM-T720 (Android 15), 23.12.2026, debug APK через `adb install -r` без видалення. Трафік ішов лише на локальну фікстуру через `adb reverse`. Пароль — тестовий, згенерований для цієї перевірки.

- Збереження сесії (5 запитів до фікстури) як «Fixture audit»: з'явився `Documents/Sprig/projects/Fixture audit/project.sprig`, 5 908 байтів, заголовок `SPP\x01`, рядків `127.0.0.1`, `Host:` і назви проєкту у файлі немає. Від натискання OK до запису файлу 5–6 с (точність mtime — 1 с). Окремо PBKDF2 на пристрої не вимірювали; на JVM він займає близько 0,8 с.
- Після `am force-stop` і холодного запуску проєкт відкрився без пароля, бо ключ запам'ятовано; в історії ті самі 5 запитів, мережевих запитів не було.
- «Забути пароль»: Sprig попросив пароль; неправильний відхилено з поясненням, файл не змінився; правильний відкрив проєкт і знову запам'ятав ключ.
- Перейменування на «Fixture renamed» змінило назву папки.
- Експорт без пароля показав попередження й відкрив системне «Зберегти як» у Download.
  - **Знайдено дефект:** після повернення з вікна вибору `onStart` запускав оновлення списку. Через це експорт відхилявся як «Сховище зайняте», а вікно вибору вже створило порожній файл на 0 байтів.
  - **Виправлено:** оновлення списку більше не блокує дію, що приходить після нього; якщо експорт падає, створений документ видаляється. `ProjectsActivityTest` тепер відтворює цей порядок. Після перевстановлення файл має 5 891 байт, заголовок `SPX\x01`.
- Імпорт цього файлу з «Перемістити» і новим паролем: з'явився «Fixture renamed (2)» (`SPP\x01`, без відкритого тексту), а вихідний файл у Download видалено.
- Перегляд коду перед злиттям, уже без пристрою:
  - **Знайдено дефект:** якщо Android завершував процес Sprig, поки відкрито «Зберегти як», експорт мовчки нічого не записував, а порожній файл лишався й виглядав як готова копія.
  - **Виправлено:** Sprig видаляє цей файл і пояснює, що треба експортувати ще раз. Новий тест у `ProjectsActivityTest` передає результат вибору процесу, який експорту не починав.
  - **Знайдено дефект у CI:** експорт або імпорт одразу після повернення з вікна вибору міг бути відхилений як «Сховище зайняте». Черга мала одне місце, і його ще займало оновлення списку. В окремій моделі цієї черги відхилялося 17 441 із 20 000 таких спроб.
  - **Виправлено:** у черзі є місце для оновлення й однієї дії, а її стан змінюється під одним блокуванням; у тій самій моделі відмов немає. Новий тест повторює цю послідовність 1000 разів.
- Видалення обох тестових проєктів: папки й запам'ятовані ключі в `no_backup/project-keys` зникли. Старий внутрішній проєкт `sprig-test-journal` лишився без змін.
- Не перевірено:
  - Android 8–10 (шлях через `WRITE_EXTERNAL_STORAGE`);
  - «Перемістити» з інших постачальників документів;
  - перенесення старого проєкту на пристрої (покрито лише JVM- і Robolectric-тестами);
  - TalkBack;
  - телефонна розкладка на пристрої.

## Історичний звіт 0.3.0

Нижче збережений звіт для 0.3.0. Нові результати робочого етапу 0.4 наведено окремо в [STAGE_0_4.md](STAGE_0_4.md).

Дата: 15 листопада 2026 року (Europe/Kyiv). Пакет: `com.ccs.sprig`. JDK17, Gradle8.13, Android compile/targetSDK36, minSDK26.

## Автоматичні перевірки

| Набір | Пройдено | Помилки / пропуски |
| --- | ---: | ---: |
| JVM core / HTTP1/2/3 / WebSocket / Intruder / Scanner / TUN / DNS | 142 | 0 / 0 |
| Android UI через Robolectric API28 | 14 | 0 / 0 |
| OAST client / JSON | 2 | 0 / 0 |
| Java Collaborator server | 6 | 0 / 0 |
| **Разом** | **164** | **0 / 0** |

Завдання Gradle: `:core:test :oast:test :collaborator-server:test :collaborator-server:distZip :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`, окремо `:app:assembleRelease`. Незмінені OAST/server suites можуть бути UP-TO-DATE; їхні останні результати включено до таблиці. Lint: **0 errors, 56 warnings**, без загального suppression baseline. 45 попереджень стосуються англомовних динамічних UI-рядків; решта — залежності, встановлені застосунки, явна підтримка cleartext, сторонні trust-manager класи та старий HTTP-history adapter. Origin TLS використовує власний перевірений шлях із hostname/chain validation. R8 також повідомляє про необов’язковий Netty BlockHound service; це не помилка складання.

## Перевірені сценарії

- HTTP/2: незалежний JDK HTTP2 client через CONNECT/TLS ALPN MITM, multiplexing, HPACK/Huffman, flow control, reset isolation, framing errors, redirect без переходу, raw-Host authority з фіксованим мережевим призначенням.
- HTTP/3: реальні QUIC TLS1.3 client/server, hostname/CA rejection, simulated-TUN MITM із початковим IP/портом, Intercept і passthrough. Новий тест підтверджує, що змінений `:authority` доходить до вибраного origin і не змінює перевірку TLS hostname. Source modules `quic` та `qpack` використовуються в тестах і APK.
- Окремий curl8.23/ngtcp2/nghttp3 `--http3-only` interop-check пройшов для 0.2.0. Для 0.3.0 цей зовнішній interop-check повторно не запускався; актуальні QUIC-регресії наведено вище.
- WebSocket: незалежний JDK WSS client → MITM → fixture, 101 разом із першим frame, 180 KiB binary, fragmented UTF-8/Ping/Pong, edit/drop/hold timeout/stop, закриття окремої сесії, неправильні handshake/frame/close encodings, WSS hostname rejection, IPv6 authority formatting. Фінальне 220 KiB text повідомлення перед Close доходить повністю. Закриття не може додати новий hold; idle дозволено, неповний frame має абсолютний deadline. Під повним WS-бюджетом звичайні HTTP capture/replay працюють.
- Intruder: точні послідовності й counts усіх чотирьох режимів, lazy trillion-combination plan, overflow, independent/global processors, numeric/UTF-8/binary boundaries, pause/resume, загальний pacing/concurrency, scoped cancel, deadlines, retries/attempt budget, RE2 grep/evidence/eviction/export. Реальний proxy fixture перевіряє binary POST, Cookie/Authorization, перерахований Content-Length і закриття власного origin socket. Newline-flood payload import відхиляється до масових allocations; aggregate memory рахує також array overhead.
- Scanner: 16 categories, per-check/global budgets, query/header/form/JSON-string insertion, captured POST opt-in/target pinning, scope/credentials, contextual reflection, repeated baseline/control differential, confidence, redacted disclosures і JSON/HTML/CSV escaping. Повільний Closeable підтверджує, що Cancel не закриває транспорт на UI-потоці.
- DNS/cancellation: numeric literals без DNS, strict malformed-literal rejection, platform order/IPv4 preference, cancellation під час resolver, який ігнорує interrupt, timeout, два workers/черга вісім, overload і видалення скасованої queued task. Тести не використовують публічний DNS або публічні цілі.
- Collaborator: авторизація/ізоляція/revoke, HTTP, DNS UDP/TCP, SOA/MX/NXDOMAIN, compression-loop rejection, SMTP sink, локальні HTTPS/SMTPS і bounded history.
- UI: головні вкладки, Scanner, Collaborator, Intruder і WebSocket; нові екрани рендеряться нативною графікою Robolectric. Чернетка900KiB й WebSocket composer200k не входять у великий saved-state parcel; Intruder переживає recreation. Перевірено queued-start Cancel, bounded UI queue, збереження повного512KiB request при скороченій response, POST opt-in після rotation. Intent handoff містить URL+ID або локальний process handoff; великі тіла/секрети не серіалізуються в Intent.

## Артефакти та практичні межі

Debug і R8 release збираються окремо. Preview APK підписується стандартним локальним Android debug-ключем для встановлення й перевірки; production-реліз потребує власного ключа. Перевіряються підпис, zip alignment, package/version, QPACK/version resources та включені GPL/LGPL/RE2J notices. Native `.so` не постачаються. Server distribution не містить тестового TLS-ключа.

У середовищі немає підключеного Android-пристрою чи підготовленого емулятора. Справжній VpnService, R8 runtime на телефоні, OEM JCA, браузери, CPU/RSS/GC/радіо/батарея й публічний DNS/VPS deployment потребують окремої перевірки. Інструкція: `DEVICE_TESTING.md`.

Повний паритет із Burp Professional і максимальна швидкодія не доведені. WebSocket extended CONNECT через H2/H3, permessage-deflate, BApp API, повний browser-driven Scanner, усі Intruder generators і streaming/pooling/resumption не реалізовані. Точні межі — `WEBSOCKET.md`, `INTRUDER.md`, `SCANNER.md`, `ARCHITECTURE.md`.
