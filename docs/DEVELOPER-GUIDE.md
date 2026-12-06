# Руководство разработчика: portable-brain

Для тех, кто меняет код, образ, правила агента или синхронизацию. Как подключить машину или агента и как
пользоваться памятью каждый день: [USER-GUIDE.md](USER-GUIDE.md); здесь устройство и справочник.

## 1. Архитектура

Три слоя с разными владельцами и жизненным циклом:

```
┌───────────────────────────── хост (Mac) ─────────────────────────────┐
│  ~/brain  (vault, данные, Obsidian)                                  │
│     ▲   ▲                                                            │
│     │   └── sync/brain-sync.sh  (launchd, rclone bisync) ──▶ облако  │
│     │ монтируется как /brain                                         │
│  ┌──┴──────────────── Docker-образ portable-brain ───────────────┐   │
│  │ Claude Code (Node 22)   brain CLI (Java 21, fat jar)           │   │
│  │ /root/.claude: CLAUDE.md + skills  (из образа при каждом старте)│   │
│  │ /opt/brain: conventions, templates, hooks, brain-tools.jar     │   │
│  └────────────────────────────────────────────────────────────────┘   │
│  ~/brain-claude → /root/.claude  (состояние Claude: логин, память)   │
└──────────────────────────────────────────────────────────────────────┘
```

Принципы:
- **Образ несёт правила, vault несёт данные.** В образ данные не кладём. Всё, что должно жить в vault
  (общие правила `agent/AGENTS.md`, шаблоны, worklog), в этом репозитории не хранится.
- **Детерминированное делает CLI, а не модель.** Индексы, поиск, валидация и создание областей выполняет
  `brain`, агент их не воспроизводит руками.
- **Самовосстановление.** Цепочка: манифест `.brain.yml` → индекс `MOC.md` → шапки заметок. Каждое звено
  пересобирается из следующего.
- **Синхронизация живёт на хосте, не в Docker.** `rclone` и `launchd` работают на Mac и никак не связаны с
  образом.

## 2. Карта репозитория

| Путь | Что там |
|:---|:---|
| `src/main/java/brain/` | CLI: `Cli`, `Init`, `Index`, `Recall`, `Schema`, `Frontmatter`, `Yamls`, `Migrate`, `Doctor`, `Connect`, `Machine`, `Host` |
| `src/test/java/brain/` | JUnit 5, по тесту на класс (`CliTest`, `RecallTest`, …) |
| `bin/brain` | обёртка над jar, задаёт UTF-8 |
| `templates/` | `note.md` (образец заметки), `area.brain.yml` (образец манифеста) |
| `conventions/` | формат манифеста, заметки, индекса и маршрутизация; агент читает из `/opt/brain/conventions/` |
| `hermes/skills/<имя>/SKILL.md` | скилы для Hermes на сервере (`brain-vault`); в образ не входят, ставятся на сервер вручную (раздел 9) |
| `skills/<имя>/SKILL.md` | скилы агента (`zapishi`, `vspomni`, `potreniruy`, `brain-init`, `setup-work`, `new-project`) |
| `hooks/check-setup.sh` | хук SessionStart (предлагает `setup-work`, если не подключена ни одна работа) |
| `claude/managed-settings.json` | регистрация хуков, ставится в `/etc/claude-code/managed-settings.json` |
| `claude/settings.json` | плагин superpowers, `outputStyle`, разрешения (allow-list `brain *`, чтение `/brain`, `/opt/brain`) |
| `CLAUDE.md` | инструкции агента (адаптер): окружение, ядро правил, импорт `@/brain/agent/AGENTS.md` |
| `Dockerfile`, `docker-compose.yml`, `docker-entrypoint.sh` | образ и запуск |
| `npx-skills.txt` | сторонние скилы, ставятся на этапе сборки образа |
| `sync/` | синхронизация vault: `brain-sync.sh`, `filters.txt`, `install-launchd.sh`, `uninstall-launchd.sh`, `install-cron.sh`, `uninstall-cron.sh`, `probe-remote.sh`, [README](../sync/README.md) |
| `test/e2e.sh`, `test/sync-test.sh`, `test/cron-install-test.sh`, `test/sync-chown-test.sh` | сквозная проверка CLI и сценарные тесты синхронизации |
| `.github/workflows/ci.yml` | CI: unit-тесты, сборка jar, e2e |
| `.claude/.plans/` | планы работ (не в `src/`; в `.gitignore` не входит, но каталог неотслеживаемый) |

## 3. Команды `brain` (CLI)

Java 21, одна зависимость — `snakeyaml`. Запуск: `brain <команда> …` (в контейнере команда в `PATH`; на хосте —
`bin/brain` с `BRAIN_JAR=target/brain-tools.jar`). Разбор аргументов простой: каждый `--флаг` берёт
следующий токен как значение; всё остальное — позиционные аргументы.

Коды возврата: `0` успех, `1` отказ или ошибка проверки, `2` нет команды или команда неизвестна.

### `brain init <путь> --area ИМЯ [--sensitivity УРОВЕНЬ] [--description ТЕКСТ] [--layout ШАБЛОН] [--keywords "a, b"]`

**Для чего:** создать область — папку с манифестом `.brain.yml` и пустым индексом `MOC.md`.
- `--sensitivity`: `public` | `personal` | `confidential`, по умолчанию `personal`; другое значение — ошибка.
- `--layout`: шаблон имени для новых заметок, по умолчанию `<topic>`.
- `--keywords`: список через запятую; помогает маршрутизации.
- Идемпотентности внутри команды нет: повторный запуск перезапишет манифест. Entrypoint вызывает `init` только
  если `.brain.yml` ещё нет.

```bash
brain init /brain/work --area work --sensitivity confidential
brain init /brain/education --area education --description "Обучение" --layout "<it|english>/<topic>" --keywords "обучение, it, english"
```

### `brain index <каталог_области>`

**Для чего:** пересобрать `MOC.md` из шапок заметок. Результат: файл с шапкой `type: index`, `generated: true` и
строками `- [[имя]] — summary`, новые сверху (порядок по имени файла, обратный).
- Отказывает (код `1`), если в каталоге нет `.brain.yml`: индекс рекурсивно обходит всё поддерево и не знает о
  границах областей. На корне `/brain` его запускать нельзя.
- Индекс плоский: он обходит поддерево целиком и складывает все найденные заметки в один `MOC.md` в том
  каталоге, где его запустили. Индекс подпапки строится отдельным вызовом на ней. После переноса заметки между
  подпапками пересоберите оба каталога (откуда и куда), чтобы убрать устаревшую запись.
- Корневой `/brain/MOC.md` ведётся вручную.

```bash
brain index /brain/education/it
```

### `brain recall <корень_vault> "<фраза>" [--max-results N] [--into УРОВЕНЬ]`

**Для чего:** найти заметки-кандидаты по ключевым словам. Печатает JSON-массив
`{name, path, summary, area, sensitivity, score}` (в stdout), код всегда `0`.
- Токенизация: фраза в нижний регистр, разбивка по всему, что не буква и не цифра (кириллица поддерживается).
- Оценка (`score`): сколько токенов фразы встречаются **подстрокой** в тексте `summary + keywords + tags`.
  Ноль — заметка пропускается. Сортировка: score по убыванию, затем имя по убыванию (свежие выше).
- По умолчанию `--max-results 3`. Обходит все каталоги верхнего уровня и все `.md`, кроме `MOC.md`.
- `--into` — **унаследованный** фильтр приватности (`Schema.canCopy`): пропускает области более защищённые, чем
  указанный уровень. Скилы им больше не пользуются: все области доступны агентам. Флаг остаётся для
  совместимости и покрыт тестами.
- Читать полную заметку после выбора кандидата должен агент (скил `vspomni`), а не CLI.

```bash
brain recall /brain "сервис авторизации" --max-results 5
```

### `brain validate <файл>`

**Для чего:** проверить один манифест `.brain.yml` или одну заметку `.md`. Каталог не принимает (код `1`).
- Манифест (файл называется `.brain.yml`, парсится целиком как YAML): нужны `schema_version: 1`, `area`,
  допустимая `sensitivity`.
- Заметка (парсится только шапка между `---`, иначе горизонтальные линии `---` в теле ломали бы разбор): нужны
  `schema_version: 1`, `date`, `summary`.
- Печатает по строке на ошибку; `0` если ошибок нет.

```bash
brain validate /brain/work/.brain.yml
brain validate /brain/work/2026-05-31_auth-service.md
```

### `brain doctor [--vault ПУТЬ] [--home ПУТЬ]`

**Для чего:** проверить машину и vault, ничего не меняя. Хранилище: `--vault`, затем `BRAIN_VAULT`, затем
`<home>/brain`; домашняя папка: `--home`, затем `user.home`. Код возврата `1`, если есть хотя бы один `FAIL`;
предупреждения (`WARN`) код не меняют. Строки вида `OK|WARN|FAIL|SKIP <проверка>: <сообщение>` и итоговая сводка.

| Проверка | Что смотрит | Когда FAIL |
|:---|:---|:---|
| `vault` | каталог есть, `agent/AGENTS.md` непустой | нет каталога или пустые правила |
| `manifests` | в каждой области (кроме `agent`, `templates`, `tasks`, скрытых) есть корректный `.brain.yml` | манифест не проходит `Schema.validateManifest` или не читается; без манифеста только WARN |
| `conflicts` | файлы `*.conflict*`, `*.sync-conflict-*` вне скрытых папок; `MOC.conflict*` игнорируются | конфликт внутри `agent/` (правила правили на двух машинах) |
| `sync` | `.sync-status`: слово `ok` и возраст | слово не `ok`; старше 24 часов — WARN; нечитаемый файл — WARN |
| `adapter codex` / `hermes` | `~/.codex/AGENTS.md`, `~/AGENTS.md` ведут на общий файл (симлинк, в том числе относительный); клиент не установлен — SKIP | оборванная ссылка, ссылка на другой файл, свой файл с другим текстом; точная копия — WARN |
| `adapter claude` | в `~/.claude/CLAUDE.md` есть строка `@<vault>/agent/AGENTS.md` | файл есть, строки нет |
| `rclone`, `launchd` | только на Mac: `rclone` в `PATH`, загружен `com.brain.sync` | только WARN; вне Mac одна строка `SKIP host` |

Адаптеры Codex и Hermes, `rclone` и `launchd` существуют на хосте, а не в контейнере, поэтому полную проверку
запускают на Mac: `mvn -q -DskipTests package && BRAIN_JAR=target/brain-tools.jar bin/brain doctor` (нужен JDK 21).
В контейнере (`BRAIN_VAULT=/brain`) команда проверяет vault, манифесты, конфликты, статус синхронизации и
подключение Claude; остальное даёт `SKIP`.

### `brain connect <codex|hermes|claude> [--vault ПУТЬ] [--home ПУТЬ]`

**Для чего:** подключить клиента к общим правилам. Идемпотентна, существующие файлы **не перезаписывает и не
правит**. Печатает `CREATED|UNCHANGED|REFUSED <сообщение>`.
- `codex` и `hermes`: создаёт симлинк `~/.codex/AGENTS.md` и `~/AGENTS.md` на `<vault>/agent/AGENTS.md` (нужные
  каталоги создаёт сама).
- `claude`: создаёт `~/.claude/CLAUDE.md` со строкой `@<vault>/agent/AGENTS.md`, если файла нет.
- Уже подключено или точная копия: `UNCHANGED`, код `0`. Другой файл, чужая или оборванная ссылка, `CLAUDE.md`
  без нужной строки: `REFUSED`, код `1`, файл не тронут; в сообщении команда `diff` или строка, которую нужно
  добавить вручную. Нет общих правил в vault: `REFUSED` (сначала дождитесь синхронизации).
- Неизвестный клиент или нет аргумента: код `2`. DeepSeek через файл не подключается: правила в него передаёт
  обёртка клиента.
- Агенту в контейнере эта команда не разрешена (`claude/settings.json`): в контейнере она создала бы ссылки в
  `/root`, а не на Mac.

### Что в коде есть, но командой не стало

- `Migrate` (`needsMigration`, `migrateNote`) — миграция шапки на текущую версию схемы. Покрыта тестами, в
  `Cli` не подключена.
- Планируется `brain mcp` (этапы 4–5); пока его нет.

## 4. Форматы данных

Единый источник — каталог `conventions/`; здесь краткая сводка.

| Объект | Правила |
|:---|:---|
| Манифест `.brain.yml` | `schema_version`, `area`, `description`, `layout`, `index` (по умолчанию `MOC.md`), `sensitivity`, `keywords` |
| Заметка | имя `YYYY-MM-DD_тема-в-kebab-case.md`; шапка: `schema_version`, `date`, `tags`, `keywords`, `related`, `summary`; тело: заголовок с эмодзи, блок TL;DR, разделы 🎯 📖 📌 🔗 |
| Индекс `MOC.md` | производные данные; только `brain index` |
| Карточка worklog | шаблон `/brain/templates/worklog-card.md` (в vault); значения, содержащие `:` или голое `-`, берём в кавычки, иначе YAML ломает `brain index` |

## 5. Образ и запуск

**Сборка** (двухэтапная): `maven:3.9-eclipse-temurin-21` собирает `brain-tools.jar`; итоговый образ —
`node:22-slim` с привитой JRE 21, Claude Code (npm), `git`, `gh`, `glab`, `ssh`, `rsync`, `python3`.

**Entrypoint** (`docker-entrypoint.sh`) при каждом старте:
1. для каждой пары `имя:sensitivity` из `BRAIN_AREAS` создаёт область, если нет `.brain.yml`;
2. копирует `CLAUDE.md` и собственные скилы из `/opt/brain/claude/` в `/root/.claude` (потому что bind-mount
   `~/brain-claude` скрывает то, что скопировал Dockerfile); чужие скилы не трогает;
3. проверяет плагин superpowers, при отсутствии ставит;
4. `exec claude "$@"`.

**Переменные окружения:**

| Переменная | Значение |
|:---|:---|
| `BRAIN_AREAS` | пары `имя:sensitivity` через пробел; по умолчанию `profile:personal work:confidential live:personal education:personal` |
| `BRAIN_MACHINE` | короткое имя машины для карточек worklog (`corp-mac`, `home-mac`); пусто — агент спрашивает |
| `BRAIN_JAR` | путь к jar для `bin/brain`; по умолчанию `/opt/brain/brain-tools.jar` |
| `BRAIN_VAULT` | корень vault для хука; по умолчанию `/brain` |
| `CLAUDE_CONFIG_DIR` | `/root/.claude`: глобальный конфиг Claude внутри монтирования |
| `CLAUDE_CODE_OAUTH_TOKEN` | токен подписки для запуска без браузера (необязательно) |

**Монтирования** (`docker-compose.yml`): `~/brain` → `/brain`; `~/IdeaProjects` → `/work/`;
`~/PycharmProjects/` → `/work/kandi`; `~/.ssh` → `/root/.ssh` только для чтения; `~/brain-claude` →
`/root/.claude`. Хост вне этих путей контейнеру не виден. Изменить набор путей можно только правкой
`docker-compose.yml` и пересозданием контейнера, из самого контейнера этого сделать нельзя.

**Что вступает в силу только после пересборки образа:** `CLAUDE.md`, скилы, хуки, `managed-settings.json`,
`conventions/`, `templates/`, код CLI. Править живую копию в контейнере можно для быстрой проверки, но
источником правды остаётся репозиторий; после правки живой копии сделайте `diff` с репозиторием.

## 6. Как расширять

### Новый скил
1. `skills/<имя>/SKILL.md` с шапкой `name:` и `description:` (по описанию Claude решает, когда его
   вызывать: пишите «Use when…»).
2. Если скил вызывает новую команду `brain`, добавьте её в `permissions.allow` в `claude/settings.json`.
3. Пересоберите образ; entrypoint скопирует скил в `/root/.claude/skills/`.

### Новый хук
Скрипт в `hooks/`, регистрация в `claude/managed-settings.json`, установка в `/opt/brain/hooks/` уже есть в
`Dockerfile` (копирует каталог целиком).

### Новая команда CLI
1. Метод `cmdXxx(String[] rest, PrintStream out)` в `Cli.java` и ветка в `switch` внутри `run`.
2. Логика в отдельном классе с публичным статическим методом (по образцу `Index`, `Recall`): `Cli` только
   разбирает аргументы и печатает.
3. Тест в `src/test/java/brain/` и, если команда доступна агенту, шаг в `test/e2e.sh`.
4. Разрешение в `claude/settings.json` (`Bash(brain xxx:*)`) и описание в этом руководстве.

### Новый тип заметки или поле шапки
Правьте `templates/note.md`, `conventions/note-format.md`, `Schema.validateNote` и тесты вместе. При смене
версии схемы повышайте `Schema.CURRENT_SCHEMA_VERSION` и дополняйте `Migrate`.

## 7. Тесты и CI

| Что | Команда | Где |
|:---|:---|:---|
| Unit-тесты (JUnit 5) | `mvn -B test` | JDK 21 |
| Сборка jar | `mvn -B -q -DskipTests package` | создаёт `target/brain-tools.jar` |
| Сквозной тест CLI | `bash test/e2e.sh` | временный vault, без Docker и Claude; проверяет init, index, recall (в том числе кириллицу и `--into`), validate |
| Установщик cron, `BRAIN_SYNC_CHOWN` | `test/cron-install-test.sh`, `test/sync-chown-test.sh` | любая Linux/macOS: подставные `crontab`, `rclone` и `chown`; 13 и 6 проверок |
| Сценарии синхронизации | `test/sync-test.sh` | **хост с `rclone`**; по умолчанию две локальные папки как «Mac» и локальный «хаб». `BRAIN_TEST_HUB=remote:folder` гоняет те же сценарии на настоящем облаке (папка удаляется) |

CI (`.github/workflows/ci.yml`) на push в `main`, теги `v*` и PR в `main`: unit-тесты → сборка jar → e2e.
Тесты синхронизации в CI не входят (нужен `rclone` и, для реального хаба, облако): запускайте их вручную перед
изменением `sync/`.

## 8. Синхронизация (`sync/`)

Полное описание и порядок подключения нового Mac: [../sync/README.md](../sync/README.md). Здесь только
справка по командам.

| Команда | Для чего |
|:---|:---|
| `sync/brain-sync.sh` | один цикл `rclone bisync`; при успехе пишет `~/brain/.sync-status` (`<время> ok`), при ошибке печатает хвост лога и возвращает код `rclone` |
| `sync/brain-sync.sh --resync` | **только человек**: первый цикл или после смены `filters.txt`; сеет маркер `RCLONE_TEST` с обеих сторон и объединяет деревья |
| `sync/brain-sync.sh --dry-run` | то же без изменений; флаги независимы (`--resync --dry-run` — разрешённая пара) |
| `sync/install-launchd.sh` | ставит LaunchAgent `com.brain.sync` (каждые 900 с и при входе) |
| `sync/uninstall-launchd.sh` | снимает расписание |
| `sync/install-cron.sh` | то же на Linux (сервер): блок в `crontab` в минуты 7, 22, 37, 52, `flock` против наложения запусков; `--print` только показывает блок |
| `sync/uninstall-cron.sh` | убирает этот блок, остальные строки `crontab` не трогает |
| `sync/probe-remote.sh <remote:папка>` | показывает, умеет ли хранилище modtime и хэши (во временной папке) |

Переменные раннера: `BRAIN_REMOTE` (обязательно, например `brainhub:brain`), `BRAIN_ROOT`, `BRAIN_SYNC_COMPARE`
(`size,modtime`), `BRAIN_SYNC_EXTRA`, `BRAIN_SYNC_MAX_DELETE` (процент числа файлов, по умолчанию 25),
`BRAIN_SYNC_STATE` (`~/.cache/brain-sync`), `BRAIN_SYNC_FILTERS`, `BRAIN_SYNC_CHOWN` (`uid:gid`, нужен, когда
rclone работает от root, а агент читает vault от другого uid, как Hermes в Docker), `RCLONE`.

Инварианты, которые нельзя ломать:
- всегда `--checkers 2 --transfers 2 --tpslimit 2`: без них Mail.ru включает антибот и блокирует час;
- `--check-access` и маркер `RCLONE_TEST`: обычный запуск обязан упасть, если маркера нет (подключена не та или
  пустая папка);
- `--local-unicode-normalization`: Mail.ru отвергает раздельные Unicode-символы в именах;
- `--backup-dir1/2`: всё перезаписанное и удалённое уходит в корзины, а не пропадает;
- `.sync-status` локальный и в хаб не попадает (он в `filters.txt`);
- смена `filters.txt` требует `--resync` на каждой машине по очереди (раннер хранит хэш фильтров и откажется
  работать).

## 9. Агенты и адаптеры

Подключение агента — это ссылка (адаптер) на `agent/AGENTS.md` в том месте, откуда агент читает инструкции.
Пошаговая инструкция для пользователя: [USER-GUIDE.md](USER-GUIDE.md), раздел 5. Здесь устройство.

### Как сейчас устроены адаптеры

| Клиент | Адаптер | Как проверяется | Особенности |
|:---|:---|:---|:---|
| Claude Code (Docker) | `/root/.claude/CLAUDE.md` из образа со строкой `@/brain/agent/AGENTS.md` | `brain doctor` в контейнере: `adapter claude` | vault смонтирован как `/brain`; файл копируется entrypoint-ом при каждом старте |
| Claude Code (хост) | `~/.claude/CLAUDE.md` со строкой `@<vault>/agent/AGENTS.md` | `brain doctor`: `adapter claude` | `brain connect claude` создаёт файл, существующий не правит |
| Codex | симлинк `~/.codex/AGENTS.md` | `brain doctor`: `adapter codex` | |
| Hermes (хост Mac) | симлинк `~/AGENTS.md`, запуск `--in ~/` | `brain doctor`: `adapter hermes` | `SOUL.md` не трогать |
| Hermes (Docker, VPS) | относительный симлинк `/root/.hermes/AGENTS.md` -> `brain/agent/AGENTS.md` | в контейнере: `ls -l /opt/data/AGENTS.md` | см. ниже |

Правила, общие для всех:
- **Один источник.** Адаптер — ссылка или одна строка импорта, не копия. Копия допустима только там, где ссылки
  запрещены; `brain doctor` показывает её как `WARN`, потому что она перестанет следовать правкам.
- **Существующие файлы не перезаписываются** ни `brain connect`, ни ручной инструкцией: чужой файл читают и
  решают, сливать ли.
- **В Docker ссылка относительная**, иначе она оборвана с одной из сторон (путь хоста не существует в
  контейнере, путь контейнера не существует на хосте).

### Hermes в Docker (VPS)

- Hermes читает `AGENTS.md` из **рабочего каталога** сессии, родительские каталоги не просматривает. Шлюз (чаты)
  берёт каталог из `terminal.cwd` в `config.yaml` (`/opt/data`); консоль через `docker exec` наследует каталог
  контейнера (`/opt/hermes`), поэтому её запускают с `-w /opt/data`.
- Защита записи Hermes (`HERMES_WRITE_SAFE_ROOT`, у нас `/opt/data`) разрешает ему писать в `/opt/data/brain`; сам
  `AGENTS.md` и `SOUL.md` он перезаписывать не должен.
- Процессы Hermes идут от `uid 10000`, `rclone` на хосте от root: после каждого синка vault передаётся
  пользователю агента (`BRAIN_SYNC_CHOWN=10000:10000`), иначе агент не сможет писать карточки.
- `rclone.conf` лежит в `/root/.config/rclone/` (вне монтируемой папки): контейнер его не видит. На сервере свой
  пароль приложения Mail.ru, токен с Mac не переносят.
- В контейнере нет команды `brain`, поэтому агенту нужен скилл `hermes/skills/brain-vault/SKILL.md`. Установка:
  `mkdir -p /root/.hermes/skills/note-taking/brain-vault`, копия файла, `chown -R 10000:10000` на эту папку;
  Hermes сканирует скилы при старте сессии. Описание скилла в Hermes ограничено 60 символами.
- `/opt/hermes-src` на сервере — клон `NousResearch/hermes-agent` с локальными правками. Свои настройки compose
  кладут в `docker-compose.override.yml`, а не в отслеживаемый файл.
- Расписание на сервере: `sync/install-cron.sh` (блок между маркерами `# >>> brain-sync` и `# <<< brain-sync`,
  `flock -n`, минуты 7, 22, 37, 52). Тесты: `test/cron-install-test.sh`, `test/sync-chown-test.sh`.

### Как добавить нового клиента в `brain connect` и `brain doctor`

1. В `Machine.clients(home)` добавьте `Client(имя, marker, adapter, kind)`: `marker` — каталог, по наличию которого
   `doctor` считает клиента установленным (иначе `SKIP`), `adapter` — файл, который должен нести правила, `kind` —
   `SYMLINK` (ссылка на общий файл) или `IMPORT_LINE` (строка `@путь` внутри файла).
2. `Doctor.checkAdapters` и `Connect.connect` перебирают `Machine.clients`, отдельного кода для нового клиента с
   существующим `kind` писать не надо.
3. Тесты: `DoctorTest` (клиент не установлен, нет адаптера, верный, оборванный, чужой) и `ConnectTest` (создан,
   повторный запуск, отказ при чужом файле), по образцу `codex`.
4. Новый вид адаптера (не ссылка и не строка импорта): добавьте значение `Machine.Kind` и ветки в `Doctor` и
   `Connect`; перед этим решите, как он проверяется командой `doctor` и почему не перезапишет чужой файл.
5. Опишите клиента в таблицах USER-GUIDE (раздел 2) и этой справке. Клиенты без файла инструкций (API) в
   `brain connect` не добавляются: им нужна обёртка.

## 10. Рабочий процесс над репозиторием

Это правила из `agent/AGENTS.md` (vault); `CLAUDE.md` в репозитории держит минимум на случай, если vault не
смонтирован.

- **Ветки (GitFlow):** `feature/<KEY-n>` от `develop`, обратно в `develop` без fast-forward. Создавать:
  `git switch --no-track -c feature/<имя> <старт>`; upstream ставится первым `git push -u origin <ветка>`. В
  `main` и `develop` напрямую не коммитят. (Сейчас `develop` отстаёт от `main`, пока `sync/` не слит в
  `develop`: проверяйте `git branch -vv` перед тем, как выбирать базу.)
- **Коммиты:** Conventional Commits, `<type>(<scope>): <summary>` на английском, повелительное наклонение,
  без точки; scope — идентификатор задачи или имя ветки. Без trailer'ов об авторстве и упоминаний ИИ. Автор — как
  в истории (`git log -5 --format='%an <%ae>'`); в контейнере без `user.email` передавайте
  `git -c user.name=… -c user.email=… commit`, глобальный конфиг не меняйте.
- **Без вашего OK ничего не коммитим, не пушим и не открываем MR/PR.** Перед коммитом проверяйте
  `git branch --show-current`.
- **MR/PR** содержит три секции: *What was done*, *Affected endpoints* (или `N/A`), *Test plan* (шаги,
  которые ревьюер выполнит с нуля; «тесты прогнаны» не считается проверкой).
- **Большая многошаговая фича** начинается с плана в `.claude/.plans/YYYY-MM-DD-<фича>.md` (не в
  `docs/superpowers/plans/` и не в `src/`).
- **Правила агента** правятся только в `CLAUDE.md` репозитория. Живая копия `/root/.claude/CLAUDE.md` создаётся
  при сборке и каждом старте; если правили её напрямую, продублируйте правку в репозиторий и сравните
  `diff`.
- **Не выносить наружу:** содержимое областей `work` и `confidential` не попадает в публичные репозитории,
  описания MR и внешние сервисы без OK. Это относится и к документации в этом репозитории.

## 11. Известные ограничения

- Поиск ключевой (подстрока в `summary`, `keywords`, `tags`): синонимов и опечаток не понимает. Качество
  зависит от `keywords` в шапке.
- `brain index` плоский и не знает границ областей: запущенный на каталоге выше области, он смешал бы заметки
  разных областей (поэтому CLI отказывает без `.brain.yml`). Индекс каждой подпапки строится отдельным вызовом.
- `brain init` перезаписывает существующий манифест; защита стоит только в entrypoint.
- `--into` и `Schema.canCopy` — наследие модели с границами приватности, которую заменило «все области
  доступны». Не опирайтесь на них в новом коде.
- `--max-delete` в синхронизации считает файлы, а не байты.
- `README.md` и `README.ru.md` описывают базовый запуск и CLI и не описывают синхронизацию, worklog и общие
  правила агентов; полная картина — в этих двух руководствах.
