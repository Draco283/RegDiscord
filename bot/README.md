# RegDiscord Bot (Node.js)

Отдельный Discord-бот для плагина RegDiscord. Бот не хранит пароли и не знает коды заранее: он показывает панель с кнопкой «Подать заявку», принимает код и возраст через окно Discord и отправляет их в HTTP API плагина.

## Требования

- Node.js 18+.
- Discord-приложение с ботом.
- Плагин RegDiscord на Paper с настроенным `api.secret`.
- Доступ бота к `PLUGIN_API_URL`.
- Право «Управление сервером» для отправки панели через `/panel`.
- Права **View Channel** и **Send Messages** у бота в канале с панелью.

## Настройка Discord

1. Создайте приложение на https://discord.com/developers/applications.
2. Добавьте бота, перевыпустите токен.
3. Привилегированные intents не нужны: боту достаточно стандартного доступа к guilds и `applications.commands`.
4. Пригласите бота:
   ```
   https://discord.com/api/oauth2/authorize?client_id=ВАШ_CLIENT_ID&permissions=3072&scope=bot%20applications.commands
   ```
   `3072` — это **View Channels** + **Send Messages**. Если бот уже приглашён с `permissions=0`, выдайте ему эти права на канал вручную.
5. Скопируйте ID сервера (не канала), если хотите мгновенную регистрацию `/panel`.

## Установка

```powershell
cd bot
npm install
copy .env.example .env
```

Заполните `.env`:

```dotenv
DISCORD_TOKEN=токен_бота
DISCORD_GUILD_ID=123456789012345678
# Локально; для Cloudflare Tunnel — https://<домен>/api/link
PLUGIN_API_URL=http://127.0.0.1:8765
SHARED_SECRET=тот_же_секрет_что_в_config.yml
```

Бот подписывает каждый запрос HMAC-SHA256 (`X-RegDiscord-*`), передаёт `requestId` и повторяет только временные ошибки. Для Cloudflare Tunnel используйте HTTPS-URL: TLS завершается на Cloudflare, а плагин остаётся на loopback.

Запуск:

```powershell
npm start
```

После запуска выполните в нужном канале Discord:

```text
/panel
```

Появится сообщение с кнопкой «Подать заявку». Нажимать кнопку могут все пользователи канала; `/panel` — только те, у кого есть право «Управление сервером».

## Плагин и бот на разных машинах

По умолчанию плагин слушает только `127.0.0.1`. Если бот на другой машине:

1. В `plugins/RegDiscord/config.yml` установите `api.bind: "0.0.0.0"`.
2. Откройте порт `api.port` только для IP бота через firewall.
3. Надёжнее поставить HTTPS-прокси (Caddy/Nginx) и использовать `https://...`.
4. В `.env` укажите внешний URL плагина.

Не открывайте HTTP API в интернет без TLS и ограничения по IP: секрет передаётся в заголовке.

## Панель и заявка

`/panel` — отправляет в текущий канал сообщение с кнопкой «Подать заявку». Команда доступна пользователям с правом «Управление сервером».

Кнопка открывает окно с двумя полями:

- **Код из Minecraft** — код, который показан в игре.
- **Возраст** — число от 1 до 120.

Ответ эфемерный: виден только автору заявки. Код одноразовый и живёт ограниченное время (`auth.code-ttl-seconds`). Возраст сохраняется плагином в `players.json`.

## Другой бот / другая реализация

Бот не обязателен именно этот. Любой бот может вызывать контракт:

```
POST /api/link
Authorization: Bearer <api.secret>
Content-Type: application/json
X-RegDiscord-Timestamp: <unix-seconds>
X-RegDiscord-Nonce: <random-hex-16-bytes>
X-RegDiscord-Signature: <hex HMAC-SHA256(secret, timestamp + "." + nonce + "." + body)>

{"code":"ABC123","discordId":"123456789012345678","age":18,"requestId":"uuid"}
```

`age` необязателен для старых клиентов; допустимый возраст — от 1 до 120.

Успех:

```json
{"status":"OK","message":"Minecraft-аккаунт привязан.","completed":true}
```

`completed: true` — игрок уже проходил пароль в текущей сессии, и подключение можно завершать. `completed: false` — привязка сохранена, но игроку всё равно нужно войти с паролем.

Ошибки: `INVALID_CODE`, `EXPIRED_CODE`, `NOT_REGISTERED`, `ALREADY_LINKED`, `DISCORD_ALREADY_LINKED`, `UNAUTHORIZED`, `BAD_REQUEST`, `METHOD_NOT_ALLOWED`, `UNSUPPORTED_MEDIA_TYPE`, `PAYLOAD_TOO_LARGE`, `INTERNAL_ERROR`.

## Безопасность

- Не коммитьте `.env`.
- Не используйте старый токен из прежней версии проекта: он был скомпрометирован.
- Секрет должен быть длинным и случайным. Пример генерации:
  ```powershell
  -join ((48..57)+(65..90)+(97..122) | Get-Random -Count 48 | ForEach-Object {[char]$_})
  ```
- Бот имеет доступ только к привязке; он не может читать пароли или `players.json`. Возраст сохраняется плагином в `players.json`.
- Повторные попытки выполняются только для сетевых сбоев, `408`, `425`, `429` и `5xx`; `requestId` не меняется между попытками, поэтому код не расходуется дважды.
- Ответы `429`/`403` содержат `Retry-After`; бот показывает пользователю, сколько ждать, и не банит за обычные лаги сети.
- HMAC защищает запрос от подмены и replay; сам секрет передаётся только по HTTPS (или по loopback).
