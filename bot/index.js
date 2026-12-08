import dotenv from 'dotenv';
import { createHmac, randomBytes, randomUUID } from 'node:crypto';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  ActionRowBuilder,
  ButtonBuilder,
  ButtonStyle,
  Client,
  Events,
  GatewayIntentBits,
  MessageFlags,
  ModalBuilder,
  PermissionFlagsBits,
  SlashCommandBuilder,
  TextInputBuilder,
  TextInputStyle,
} from 'discord.js';

dotenv.config({ path: join(dirname(fileURLToPath(import.meta.url)), '.env') });

const env = (name) => (process.env[name] ?? '').trim();

const token = env('DISCORD_TOKEN');
const guildId = env('DISCORD_GUILD_ID');
const apiUrl = env('PLUGIN_API_URL');
const sharedSecret = env('SHARED_SECRET');

if (!token || !apiUrl || !sharedSecret || token === 'CHANGE_ME' || sharedSecret === 'CHANGE_ME') {
  console.error('Заполните DISCORD_TOKEN, PLUGIN_API_URL и SHARED_SECRET в .env.');
  process.exit(1);
}
if (sharedSecret.length < 16) {
  console.warn('SHARED_SECRET короче 16 символов. Используйте длинную случайную строку.');
}

let apiEndpoint;
try {
  const url = new URL(apiUrl);
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    throw new Error('unsupported protocol');
  }
  url.pathname = url.pathname.replace(/\/+$/, '') || '/';
  if (url.pathname === '/') {
    url.pathname = '/api/link';
  }
  apiEndpoint = url.toString();

  const localHosts = new Set(['127.0.0.1', 'localhost', '::1', '[::1]']);
  if (url.protocol !== 'https:' && !localHosts.has(url.hostname)) {
    console.warn('PLUGIN_API_URL использует HTTP вне localhost. Для Cloudflare Tunnel нужен HTTPS.');
  }
} catch {
  console.error('PLUGIN_API_URL должен быть корректным URL, например https://bot.example.com/api/link.');
  process.exit(1);
}

const PANEL_BUTTON_ID = 'regdiscord_apply';
const PANEL_MODAL_ID = 'regdiscord_link_modal';
const CODE_INPUT_ID = 'regdiscord_code';
const AGE_INPUT_ID = 'regdiscord_age';

const MAX_ATTEMPTS = 3;
const ATTEMPT_TIMEOUT_MS = 8_000;
const TOTAL_TIMEOUT_MS = 25_000;
const RETRYABLE_STATUS = new Set([408, 425, 429, 500, 502, 503, 504]);

const panelCommand = new SlashCommandBuilder()
  .setName('panel')
  .setDescription('Отправить панель привязки Minecraft к Discord')
  .setDefaultMemberPermissions(PermissionFlagsBits.ManageGuild)
  .setDMPermission(false);

class PluginError extends Error {
  constructor(message, { retryAfterSeconds = null } = {}) {
    super(message);
    this.name = 'PluginError';
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

const client = new Client({ intents: [GatewayIntentBits.Guilds] });

client.once(Events.ClientReady, async (readyClient) => {
  console.log(`Бот запущен как ${readyClient.user.tag}.`);
  try {
    await registerCommands(readyClient);
  } catch (error) {
    console.error('Не удалось зарегистрировать /panel:', error.message);
  }
});

client.on(Events.InteractionCreate, async (interaction) => {
  if (interaction.isChatInputCommand() && interaction.commandName === 'panel') {
    await sendPanel(interaction);
    return;
  }

  if (interaction.isButton() && interaction.customId === PANEL_BUTTON_ID) {
    await showApplicationModal(interaction);
    return;
  }

  if (interaction.isModalSubmit() && interaction.customId === PANEL_MODAL_ID) {
    await handleApplication(interaction);
  }
});

client.on(Events.Error, (error) => {
  console.error('Ошибка Discord-клиента:', error);
});

client.on(Events.Warn, (message) => {
  console.warn('Предупреждение Discord-клиента:', message);
});

process.on('unhandledRejection', (error) => {
  console.error('Необработанная ошибка:', error);
});
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);

await client.login(token).catch((error) => {
  console.error('Не удалось войти в Discord:', error.message);
  process.exit(1);
});

function panelPayload() {
  return {
    content: [
      '**Привязка Minecraft к Discord**',
      'Нажмите «Подать заявку», укажите код из окна Minecraft и свой возраст.',
      'Код можно получить при входе на сервер; кнопка «Новый код» есть в окне привязки.',
    ].join('\n'),
    components: [
      new ActionRowBuilder().addComponents(
        new ButtonBuilder()
          .setCustomId(PANEL_BUTTON_ID)
          .setLabel('Подать заявку')
          .setStyle(ButtonStyle.Success),
      ),
    ],
  };
}

async function sendPanel(interaction) {
  try {
    if (!interaction.channel || !interaction.channel.isTextBased()) {
      await interaction.reply({
        content: 'Панель можно отправить только в текстовый канал сервера.',
        flags: MessageFlags.Ephemeral,
      });
      return;
    }

    await interaction.channel.send(panelPayload());
    await interaction.reply({
      content: 'Панель отправлена.',
      flags: MessageFlags.Ephemeral,
    });
  } catch (error) {
    console.error('Не удалось отправить панель:', error.message);
    if (!interaction.replied && !interaction.deferred) {
      await interaction.reply({
        content: 'Не удалось отправить панель. Проверьте права бота на канал.',
        flags: MessageFlags.Ephemeral,
      }).catch(() => {});
    }
  }
}

async function showApplicationModal(interaction) {
  const modal = new ModalBuilder()
    .setCustomId(PANEL_MODAL_ID)
    .setTitle('Привязка Minecraft')
    .addComponents(
      new ActionRowBuilder().addComponents(
        new TextInputBuilder()
          .setCustomId(CODE_INPUT_ID)
          .setLabel('Код из Minecraft')
          .setPlaceholder('Например, A7K2P9')
          .setStyle(TextInputStyle.Short)
          .setMinLength(4)
          .setMaxLength(16)
          .setRequired(true),
      ),
      new ActionRowBuilder().addComponents(
        new TextInputBuilder()
          .setCustomId(AGE_INPUT_ID)
          .setLabel('Возраст')
          .setPlaceholder('Например, 18')
          .setStyle(TextInputStyle.Short)
          .setMinLength(1)
          .setMaxLength(3)
          .setRequired(true),
      ),
    );

  try {
    await interaction.showModal(modal);
  } catch (error) {
    console.error('Не удалось показать окно привязки:', error.message);
  }
}

async function handleApplication(interaction) {
  try {
    await interaction.deferReply({ flags: MessageFlags.Ephemeral });
  } catch (error) {
    console.error('Не удалось подтвердить взаимодействие:', error.message);
    return;
  }

  const code = interaction.fields.getTextInputValue(CODE_INPUT_ID).trim().toUpperCase();
  const ageText = interaction.fields.getTextInputValue(AGE_INPUT_ID).trim();
  const age = Number(ageText);

  if (!code) {
    await interaction.editReply({ content: 'Введите код из Minecraft.' }).catch(() => {});
    return;
  }
  if (!Number.isInteger(age) || age < 1 || age > 120) {
    await interaction.editReply({
      content: 'Возраст должен быть числом от 1 до 120.',
    }).catch(() => {});
    return;
  }

  let content;
  try {
    const result = await callPlugin(code, interaction.user.id, age);
    content = responseText(result);
  } catch (error) {
    console.error('Запрос к плагину не удался:', error.message);
    if (error instanceof PluginError) {
      content = error.message;
    } else if (error.name === 'AbortError') {
      content = 'Плагин не ответил вовремя. Попробуйте ещё раз.';
    } else {
      content = 'Не удалось связаться с плагином. Проверьте PLUGIN_API_URL, сервер и туннель.';
    }
  }

  try {
    await interaction.editReply({ content });
  } catch (error) {
    console.error('Не удалось отправить ответ:', error.message);
  }
}

async function registerCommands(readyClient) {
  if (guildId) {
    try {
      const guild = readyClient.guilds.cache.get(guildId)
        ?? await readyClient.guilds.fetch(guildId);
      await guild.commands.set([panelCommand]);
      console.log(`Команда /panel зарегистрирована на сервере ${guild.name}.`);
      return;
    } catch (error) {
      console.warn(`Сервер ${guildId} недоступен, регистрирую глобальную команду: ${error.message}`);
    }
  }

  if (!readyClient.application) {
    throw new Error('Discord application ещё не готов.');
  }
  await readyClient.application.commands.set([panelCommand]);
  console.log('Глобальная команда /panel зарегистрирована.');
}

/**
 * Один и тот же requestId используется для всех попыток: если плагин уже
 * привязал аккаунт, но ответ потерялся в туннеле, retry вернёт сохранённый ответ,
 * а не «код не найден».
 */
async function callPlugin(code, discordId, age) {
  const requestId = randomUUID();
  const payload = { code, discordId, age, requestId };
  const body = JSON.stringify(payload);
  const deadline = Date.now() + TOTAL_TIMEOUT_MS;
  let lastError = null;

  for (let attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    const remaining = deadline - Date.now();
    if (remaining <= 0) {
      break;
    }

    const timeoutMs = Math.min(ATTEMPT_TIMEOUT_MS, remaining);
    try {
      const result = await sendOnce(body, requestId, timeoutMs);
      const retryable = RETRYABLE_STATUS.has(result.response.status)
        || result.data.status === 'STALE_REQUEST';

      if (!retryable) {
        return result;
      }

      lastError = retryableError(result);
      if (attempt >= MAX_ATTEMPTS) {
        break;
      }

      const delay = retryDelay(attempt, result.response.headers.get('retry-after'), deadline);
      if (delay === null) {
        break;
      }
      console.warn(`Повтор запроса к плагину (${requestId}), попытка ${attempt + 1}.`);
      await sleep(delay);
    } catch (error) {
      lastError = error instanceof PluginError
        ? error
        : new PluginError(
          error.name === 'AbortError'
            ? 'Плагин не ответил вовремя. Попробуйте ещё раз.'
            : 'Не удалось связаться с плагином. Проверьте сервер и туннель.',
        );

      if (attempt >= MAX_ATTEMPTS) {
        break;
      }
      const delay = retryDelay(attempt, null, deadline);
      if (delay === null) {
        break;
      }
      console.warn(`Ошибка запроса к плагину (${requestId}), попытка ${attempt + 1}: ${error.message}`);
      await sleep(delay);
    }
  }

  throw lastError ?? new PluginError('Плагин временно недоступен. Попробуйте позже.');
}

async function sendOnce(body, requestId, timeoutMs) {
  const timestamp = Math.floor(Date.now() / 1000).toString();
  const nonce = randomBytes(16).toString('hex');
  const signature = createHmac('sha256', sharedSecret)
    .update(`${timestamp}.${nonce}.${body}`)
    .digest('hex');

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const response = await fetch(apiEndpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'application/json',
        Authorization: `Bearer ${sharedSecret}`,
        'X-RegDiscord-Timestamp': timestamp,
        'X-RegDiscord-Nonce': nonce,
        'X-RegDiscord-Signature': signature,
        'X-Request-Id': requestId,
        'User-Agent': 'RegDiscordBot/2.0',
      },
      body,
      signal: controller.signal,
    });

    const text = await response.text();
    let data = {};
    if (text) {
      try {
        data = JSON.parse(text);
      } catch {
        // Cloudflare/прокси могли вернуть HTML. Ниже используем HTTP-статус.
      }
    }
    if (data === null || typeof data !== 'object') {
      data = {};
    }
    return { response, data };
  } catch (error) {
    if (error.name === 'AbortError') {
      throw new PluginError('Плагин не ответил вовремя. Попробуйте ещё раз.');
    }
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

function retryableError(result) {
  const status = result.response.status;
  const retryAfterSeconds = parseRetryAfterSeconds(result.response.headers.get('retry-after'));

  if (result.data.status === 'RATE_LIMITED' || status === 429) {
    return new PluginError(
      `Слишком много запросов. Подождите ${formatWait(retryAfterSeconds)} и попробуйте снова.`,
      { retryAfterSeconds },
    );
  }
  if (result.data.status === 'IP_BANNED' || status === 403) {
    return new PluginError(
      `Слишком много ошибок с вашего IP. Попробуйте позже${retryAfterSeconds ? ` (${formatWait(retryAfterSeconds)})` : ''}.`,
      { retryAfterSeconds },
    );
  }
  if (status >= 500) {
    return new PluginError(
      'Плагин или туннель временно недоступен. Попробуйте ещё раз через несколько секунд.',
    );
  }
  return new PluginError(
    result.data.message || `Плагин вернул HTTP ${status}.`,
  );
}

function retryDelay(attempt, retryAfterHeader, deadline) {
  const retryAfterSeconds = parseRetryAfterSeconds(retryAfterHeader);
  if (retryAfterSeconds !== null && Date.now() + retryAfterSeconds * 1000 >= deadline) {
    return null;
  }

  const base = Math.min(4_000, 400 * (2 ** (attempt - 1)));
  const jitter = Math.floor(Math.random() * 250);
  const delay = Math.max(base + jitter, (retryAfterSeconds ?? 0) * 1000);
  if (Date.now() + delay >= deadline) {
    return null;
  }
  return delay;
}

function parseRetryAfterSeconds(value) {
  if (!value) {
    return null;
  }
  const numeric = Number(value);
  if (Number.isFinite(numeric) && numeric >= 0) {
    return Math.ceil(numeric);
  }
  const date = Date.parse(value);
  if (Number.isFinite(date)) {
    return Math.max(0, Math.ceil((date - Date.now()) / 1000));
  }
  return null;
}

function formatWait(seconds) {
  if (!Number.isFinite(seconds) || seconds <= 0) {
    return 'немного';
  }
  return seconds < 60 ? `${seconds} сек.` : `${Math.ceil(seconds / 60)} мин.`;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function responseText({ response, data }) {
  if (data.status === 'OK') {
    return data.completed
      ? 'Готово. Minecraft-аккаунт привязан. Вход завершится автоматически.'
      : 'Готово. Minecraft-аккаунт привязан. Вернитесь в игру и войдите с паролем.';
  }

  const retryAfterSeconds = parseRetryAfterSeconds(response.headers.get('retry-after'));

  switch (data.status) {
    case 'INVALID_CODE':
      return 'Код не найден. Проверьте код в окне Minecraft или нажмите «Новый код».';
    case 'EXPIRED_CODE':
      return 'Код истёк. Нажмите «Новый код» в окне Minecraft.';
    case 'NOT_REGISTERED':
      return 'Для этого кода нет Minecraft-аккаунта.';
    case 'ALREADY_LINKED':
      return 'Этот Minecraft-аккаунт уже привязан к Discord.';
    case 'DISCORD_ALREADY_LINKED':
      return 'Этот Discord уже привязан к другому Minecraft-аккаунту.';
    case 'RATE_LIMITED':
      return `Слишком много запросов. Подождите ${formatWait(retryAfterSeconds)} и попробуйте снова.`;
    case 'IP_BANNED':
      return `Слишком много ошибок с вашего IP. Попробуйте позже${retryAfterSeconds ? ` (${formatWait(retryAfterSeconds)})` : ''}.`;
    case 'UNAUTHORIZED':
      return 'Бот не авторизован в плагине. Проверьте SHARED_SECRET.';
    case 'STALE_REQUEST':
      return 'Время запроса истекло. Попробуйте ещё раз.';
    case 'REPLAY':
      return 'Запрос уже был обработан. Проверьте привязку в игре.';
    case 'BAD_REQUEST':
      return 'Плагин отклонил запрос. Проверьте код и настройки.';
    case 'PAYLOAD_TOO_LARGE':
      return 'Запрос слишком большой. Проверьте код.';
    default:
      break;
  }

  if (response.status === 401) {
    return 'Бот не авторизован в плагине. Проверьте SHARED_SECRET.';
  }
  if (response.status === 403) {
    return 'Доступ временно заблокирован. Попробуйте позже.';
  }
  if (response.status === 429) {
    return `Слишком много запросов. Подождите ${formatWait(retryAfterSeconds)}.`;
  }
  return data.message || `Плагин вернул HTTP ${response.status}.`;
}

function shutdown() {
  client.destroy();
  process.exit(0);
}
