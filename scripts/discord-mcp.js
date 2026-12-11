#!/usr/bin/env node
'use strict';

const READ_SUBS = ['search', 'fetch', 'history', 'get-image', 'lol', 'ow', 'ens', 'run'];

/** Builds the bridge payload for a whitelisted sub, or throws on a bad one. */
function buildPayload(sub, args) {
  const a = Array.isArray(args) ? args.map(String) : [];
  const p = {};
  const json = (s) => (s ? JSON.parse(s) : {});
  switch (sub) {
    case 'search':
      p.action = 'search_messages';
      p.query = a[0] || '';
      if (a[1]) p.limit = parseInt(a[1], 10);
      break;
    case 'fetch':
      p.action = 'fetch_message';
      p.message_id = a[0] || '';
      break;
    case 'history':
      p.action = 'channel_history';
      if (a[0]) p.limit = parseInt(a[0], 10);
      break;
    case 'get-image':
      p.action = 'get_image';
      p[(a[0] || '').startsWith('http') ? 'url' : 'message_id'] = a[0] || '';
      break;
    case 'run':
      p.action = 'run_command';
      p.command = json(a[0]);
      break;
    case 'lol':
    case 'ow':
    case 'ens':
      p.action = sub === 'lol' ? 'league' : sub === 'ow' ? 'overwatch' : 'enshrouded';
      p.op = a[0] || '';
      Object.assign(p, json(a[1]));
      break;
    default:
      throw new Error(`unknown sub '${sub}' (allowed: ${READ_SUBS.join(', ')})`);
  }
  return p;
}

async function callBridge(sub, args) {
  const url = process.env.DISCORD_BRIDGE_URL;
  // Long-lived chat processes pass a token file the bot rewrites each turn (current speaker).
  let token = process.env.DISCORD_BRIDGE_TOKEN;
  const tokenFile = process.env.DISCORD_BRIDGE_TOKEN_FILE;
  if (tokenFile) {
    try { token = require('fs').readFileSync(tokenFile, 'utf8').trim(); } catch (e) { /* keep env */ }
  }
  if (!url || !token) return 'discord bridge is not available in this context (no token)';
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Bridge-Token': token },
    body: JSON.stringify(buildPayload(sub, args)),
  });
  return await res.text();
}

const TOOL = {
  name: 'discord',
  description:
    'Live Discord tools through the bot. sub is one of: ' +
    'search ["text", limit?] | fetch [message_id] | history [limit?] | get-image [message_id|url] ' +
    '(then Read the returned path) | lol [op, json?] (ops: account rank matches match timeline build ' +
    'item champion active mastery) | ow [op, json?] (search player stats check track untrack roster) | ens [op, json?] (Enshrouded server: status start stop restart ' +
    'update log settings set game; see the ENSHROUDED sections of your instructions) | ' +
    'run [command-json] - post live: {"action":"send_to_channel","message":"..","channel_id"?:"..",' +
    '"reply_to"?:"<message id>"} (returns message_ids; several sends = several messages), ' +
    '{"action":"react","message_id":"..","emoji":".."}, {"action":"edit_message","message_id":"..",' +
    '"content":".."}, {"action":"delete_message","message_id":".."}. args is the list of positional args, json args as a JSON string, ' +
    'e.g. sub "lol", args ["rank", "{\\"id\\":\\"Player7#Soe\\"}"].',
  inputSchema: {
    type: 'object',
    properties: {
      sub: { type: 'string', enum: READ_SUBS },
      args: { type: 'array', items: { type: 'string' } },
    },
    required: ['sub'],
  },
};

function send(msg) {
  process.stdout.write(JSON.stringify(msg) + '\n');
}

async function handle(msg) {
  const { id, method, params } = msg;
  if (id === undefined) return; // notification
  try {
    if (method === 'initialize') {
      send({
        jsonrpc: '2.0', id,
        result: {
          protocolVersion: (params && params.protocolVersion) || '2024-11-05',
          capabilities: { tools: {} },
          serverInfo: { name: 'discord', version: '1.0.0' },
        },
      });
    } else if (method === 'tools/list') {
      send({ jsonrpc: '2.0', id, result: { tools: [TOOL] } });
    } else if (method === 'tools/call') {
      const a = (params && params.arguments) || {};
      let text;
      let isError = false;
      try {
        text = await callBridge(a.sub, a.args);
      } catch (e) {
        text = String(e.message || e);
        isError = true;
      }
      send({ jsonrpc: '2.0', id, result: { content: [{ type: 'text', text }], isError } });
    } else if (method === 'ping') {
      send({ jsonrpc: '2.0', id, result: {} });
    } else {
      send({ jsonrpc: '2.0', id, error: { code: -32601, message: 'method not found' } });
    }
  } catch (e) {
    send({ jsonrpc: '2.0', id, error: { code: -32603, message: String(e.message || e) } });
  }
}

if (require.main === module) {
  let buf = '';
  process.stdin.setEncoding('utf8');
  process.stdin.on('data', (chunk) => {
    buf += chunk;
    let nl;
    while ((nl = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, nl).trim();
      buf = buf.slice(nl + 1);
      if (line) {
        try { handle(JSON.parse(line)); } catch (e) { /* ignore garbage */ }
      }
    }
  });
} else {
  module.exports = { buildPayload, READ_SUBS };
}
