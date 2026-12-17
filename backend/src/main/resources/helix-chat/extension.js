const fs = require('fs');
const http = require('http');
const path = require('path');

const PAGE_LIMIT = 5;

function issueOf(folder) {
  const match = /^issue-(\d+)$/.exec(path.basename(folder || ''));
  return match ? Number(match[1]) : 0;
}

function conversationsDir(folder) {
  return path.join(path.dirname(folder), 'conversations');
}

function agentsOf(dir, issue) {
  const names = [];
  if (fs.existsSync(path.join(dir, `issue-${issue}.json`))) {
    names.push('');
  }
  const folder = path.join(dir, `issue-${issue}`);
  if (fs.existsSync(folder)) {
    for (const file of fs.readdirSync(folder)) {
      const match = /^agent-(.+)\.json$/.exec(file);
      if (match) {
        names.push(match[1]);
      }
    }
  }
  return names;
}

function sessionBase() {
  const configured = process.env.HELIX_SESSION_URL;
  return (configured && configured.trim()) || 'http://127.0.0.1:8091';
}

function request(url, signal) {
  return new Promise((resolve, reject) => {
    const req = http.get(url, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => {
        resolve({ status: res.statusCode || 0, body: Buffer.concat(chunks).toString('utf8') });
      });
    });
    req.on('error', reject);
    if (signal) {
      if (signal.aborted) {
        req.destroy();
        return;
      }
      signal.addEventListener('abort', () => req.destroy(), { once: true });
    }
  });
}

function send(method, url, body) {
  return new Promise((resolve, reject) => {
    const payload = body == null ? '' : JSON.stringify(body);
    const target = new URL(url);
    const req = http.request({
      hostname: target.hostname,
      port: target.port,
      path: target.pathname + target.search,
      method,
      headers: {
        'Content-Type': 'application/json',
        'Content-Length': Buffer.byteLength(payload),
      },
    }, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let data = {};
        try {
          data = text ? JSON.parse(text) : {};
        } catch (error) {
          data = { detail: '会话没有读到。' };
        }
        resolve({ status: res.statusCode || 0, data });
      });
    });
    req.on('error', reject);
    req.end(payload);
  });
}

async function getJson(url) {
  const response = await request(url);
  if (response.status !== 200) {
    throw new Error('会话没有读到。');
  }
  return JSON.parse(response.body);
}

function agentQuery(agent) {
  return agent ? `?agent=${encodeURIComponent(agent)}` : '';
}

async function history(base, issue, agent) {
  const messages = [];
  let before = '';
  for (let page = 0; page < PAGE_LIMIT; page += 1) {
    const listed = `${base}/sessions/${issue}/conversations${agentQuery(agent)}`;
    const url = before ? `${listed}${agent ? '&' : '?'}before=${before}` : listed;
    const payload = await getJson(url);
    const batch = payload.messages || [];
    messages.unshift(...batch);
    if (!payload.hasMore || batch.length === 0) {
      break;
    }
    before = String(batch[0].seq);
  }
  return messages;
}

function textOf(part) {
  return String(part.text || '').trim();
}

function renderMessage(agent, message) {
  const who = message.role === 'user' ? '你' : (agent || 'agent');
  const lines = [`**${who}**`];
  for (const part of message.parts || []) {
    if (part.kind === 'text') {
      const text = textOf(part);
      if (text) {
        lines.push(text);
      }
    } else if (part.kind === 'tool') {
      lines.push(`调用 ${part.name || '工具'}${part.status === 'running' ? '…' : ''}`);
    } else if (part.kind === 'file') {
      lines.push(`文件 ${part.name || part.path || ''}`);
    }
  }
  if (message.status === 'failed') {
    lines.push('这轮没有完成。');
  }
  return lines.join('\n\n');
}

function renderTranscript(groups) {
  if (groups.length === 0) {
    return '这张 issue 还没有会话。';
  }
  return groups.map((group) => {
    const title = group.agent ? `## ${group.agent}` : '## 会话';
    const body = group.messages.map((message) => renderMessage(group.agent, message)).join('\n\n');
    return `${title}\n\n${body}`;
  }).join('\n\n');
}

async function loadTranscript(folder) {
  const issue = issueOf(folder);
  if (!issue) {
    return { issue: 0, heads: [], markdown: '这个目录不是一张 issue 的工作区。' };
  }
  const agents = agentsOf(conversationsDir(folder), issue);
  const base = sessionBase();
  const heads = [];
  for (const agent of agents) {
    const messages = await history(base, issue, agent);
    for (const message of messages) {
      heads.push({ agent, seq: message.seq });
    }
  }
  return { issue, heads, markdown: heads.length === 0 ? '这张 issue 还没有会话。' : '' };
}

async function play(folder, emit, token) {
  const transcript = await loadTranscript(folder);
  if (transcript.heads.length === 0) {
    emit(transcript.markdown);
    return transcript;
  }
  let current = null;
  for (const head of transcript.heads) {
    if (token && token.isCancellationRequested) {
      break;
    }
    if (current !== head.agent) {
      current = head.agent;
      emit(`${current ? `## ${current}` : '## 会话'}\n\n`);
    }
    const url = `${sessionBase()}/sessions/${transcript.issue}/conversations/${head.seq}/stream${agentQuery(head.agent)}`;
    await follow(url, (event, data) => {
      if (event === 'snapshot') {
        emit(`${renderMessage(head.agent, data)}\n\n`);
        return;
      }
      const line = liveLine(event, data);
      if (line) {
        emit(line);
      }
    }, token);
  }
  return transcript;
}

function follow(url, onEvent, token) {
  return new Promise((resolve, reject) => {
    const req = http.get(url, (res) => {
      if ((res.statusCode || 0) !== 200) {
        reject(new Error('会话没有跟上。'));
        res.resume();
        return;
      }
      let pending = '';
      res.setEncoding('utf8');
      res.on('data', (chunk) => {
        pending += chunk;
        const frames = pending.split('\n\n');
        pending = frames.pop() || '';
        for (const frame of frames) {
          if (frame.startsWith(':')) {
            continue;
          }
          let event = 'message';
          const data = [];
          for (const line of frame.split('\n')) {
            if (line.startsWith('event:')) {
              event = line.slice(6).trim();
            } else if (line.startsWith('data:')) {
              data.push(line.slice(5).trim());
            }
          }
          if (data.length > 0) {
            onEvent(event, JSON.parse(data.join('\n')));
          }
        }
      });
      res.on('end', resolve);
    });
    const stop = () => req.destroy();
    req.on('error', (error) => {
      if (token && token.isCancellationRequested) {
        resolve();
        return;
      }
      reject(error);
    });
    if (token && token.onCancellationRequested) {
      token.onCancellationRequested(stop);
    }
  });
}

function modelInformation() {
  return {
    id: 'session',
    name: 'Helix 会话',
    family: 'helix',
    version: '1.0.0',
    maxInputTokens: 100000,
    maxOutputTokens: 100000,
    isUserSelectable: true,
    capabilities: {},
  };
}

function workspaceFolder(vscode) {
  return vscode.workspace.workspaceFolders && vscode.workspace.workspaceFolders[0]
    ? vscode.workspace.workspaceFolders[0].uri.fsPath
    : '';
}

async function sessionText(folder, token) {
  let text = '';
  await play(folder, (part) => {
    text += part;
  }, token);
  return text;
}

function liveLine(event, data) {
  if (event === 'text' || event === 'thinking') {
    return String(data.text || '');
  }
  if (event === 'tool') {
    return `\n\n调用 ${data.name || '工具'}${data.status === 'running' ? '…' : ''}`;
  }
  if (event === 'file') {
    return `\n\n文件 ${data.name || data.path || ''}`;
  }
  return '';
}

function nonce() {
  return Math.random().toString(36).slice(2) + Date.now().toString(36);
}

function page(webview, extensionUri) {
  const token = nonce();
  const style = webview.asWebviewUri(require('vscode').Uri.joinPath(extensionUri, 'media', 'chat.css'));
  const markdown = webview.asWebviewUri(require('vscode').Uri.joinPath(extensionUri, 'media', 'markdown.js'));
  const script = webview.asWebviewUri(require('vscode').Uri.joinPath(extensionUri, 'media', 'chat.js'));
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src ${webview.cspSource} 'unsafe-inline'; script-src 'nonce-${token}';">
  <link rel="stylesheet" href="${style}">
</head>
<body>
  <div id="app">
    <header class="bar">
      <div id="tabs" class="tabs"></div>
      <button id="new" class="icon" title="新对话">+</button>
      <button id="history" class="icon" title="历史对话">◷</button>
    </header>
    <div id="historyPane" class="history" hidden></div>
    <main id="transcript" class="transcript"></main>
    <div id="mentions" class="mentions" hidden></div>
    <section class="composer">
      <div id="chips" class="chips"></div>
      <textarea id="input" rows="3" placeholder="计划、搜索、改这个工作区。@ 引用文件，Enter 发送"></textarea>
      <div class="tools">
        <button id="mode" class="pill" title="切换模式">Agent</button>
        <span id="model" class="model"></span>
        <span class="grow"></span>
        <button id="upload" class="icon" title="上传文件">⬆</button>
        <input id="file" type="file" multiple hidden>
        <button id="attach" class="icon" title="引用工作区文件">@</button>
        <button id="send" class="send" title="发送">↑</button>
      </div>
    </section>
  </div>
  <script nonce="${token}" src="${markdown}"></script>
  <script nonce="${token}" src="${script}"></script>
</body>
</html>`;
}

function activate(context) {
  const vscode = require('vscode');
  const folder = () => workspaceFolder(vscode);
  const issue = () => issueOf(folder());
  let view = null;
  let current = '';
  const streams = new Map();

  function post(message) {
    if (view) {
      view.webview.postMessage(message);
    }
  }

  async function refresh(id) {
    const number = issue();
    if (!number) {
      post({ type: 'state', issue: 0, model: '', chats: [], current: '', messages: [], error: '这个目录不是一张 issue 的工作区。' });
      return;
    }
    const listed = await send('GET', `${sessionBase()}/sessions/${number}/desk`);
    if (listed.status !== 200) {
      post({ type: 'state', issue: number, model: '', chats: [], current: '', messages: [], error: listed.data.detail || '会话没有读到。' });
      return;
    }
    const chats = listed.data.chats || [];
    let chosen = id || current;
    if (!chosen && chats.length > 0) {
      chosen = chats[0].id;
    }
    if (chosen && !chats.some((chat) => chat.id === chosen)) {
      chosen = chats.length > 0 ? chats[0].id : '';
    }
    current = chosen;
    let messages = [];
    let title = '';
    let busy = false;
    if (chosen) {
      const detail = await send('GET', `${sessionBase()}/sessions/${number}/desk/${chosen}`);
      if (detail.status === 200) {
        messages = detail.data.messages || [];
        title = detail.data.title || '';
        busy = !!detail.data.busy;
        watch(number, chosen, messages);
      }
    }
    post({
      type: 'state',
      issue: number,
      model: listed.data.model || '',
      workspace: listed.data.workspace || '',
      chats,
      current: chosen,
      title,
      busy,
      messages,
      error: '',
    });
  }

  function watch(number, id, messages) {
    for (const message of messages) {
      if (message.role !== 'assistant' || message.status !== 'running') {
        continue;
      }
      const key = `${id}:${message.seq}`;
      if (streams.has(key)) {
        continue;
      }
      streams.set(key, true);
      follow(`${sessionBase()}/sessions/${number}/desk/${id}/messages/${message.seq}/stream`, (event, data) => {
        post({ type: 'event', id, seq: message.seq, event, data });
      }).then(() => {
        streams.delete(key);
        if (current === id) {
          refresh(id);
        }
      }).catch(() => {
        streams.delete(key);
      });
    }
  }

  async function createChat() {
    const number = issue();
    if (!number) {
      return;
    }
    const created = await send('POST', `${sessionBase()}/sessions/${number}/desk`, {});
    if (created.status === 200) {
      current = created.data.id;
    }
    await refresh(current);
  }

  const provider = {
    resolveWebviewView(webviewView) {
      view = webviewView;
      webviewView.webview.options = {
        enableScripts: true,
        localResourceRoots: [context.extensionUri],
      };
      webviewView.webview.html = page(webviewView.webview, context.extensionUri);
      webviewView.webview.onDidReceiveMessage(async (message) => {
        const number = issue();
        try {
          if (message.type === 'ready' || message.type === 'refresh') {
            await refresh(message.id);
            return;
          }
          if (message.type === 'create') {
            await createChat();
            return;
          }
          if (message.type === 'open') {
            current = message.id;
            await refresh(message.id);
            return;
          }
          if (message.type === 'send') {
            const sent = await send('POST', `${sessionBase()}/sessions/${number}/desk/${message.id}/messages`, {
              text: message.text,
              mode: message.mode || 'agent',
              context: message.context || '',
              files: message.files || [],
            });
            if (sent.status !== 200) {
              post({ type: 'error', detail: sent.data.detail || '消息没有送出去。' });
            }
            await refresh(message.id);
            return;
          }
          if (message.type === 'stop') {
            await send('POST', `${sessionBase()}/sessions/${number}/desk/${message.id}/stop`, {});
            await refresh(message.id);
            return;
          }
          if (message.type === 'remove') {
            await send('DELETE', `${sessionBase()}/sessions/${number}/desk/${message.id}`);
            if (current === message.id) {
              current = '';
            }
            await refresh('');
            return;
          }
          if (message.type === 'rename') {
            await send('POST', `${sessionBase()}/sessions/${number}/desk/${message.id}/rename`, { title: message.title });
            await refresh(message.id);
            return;
          }
          if (message.type === 'files') {
            post({ type: 'files', items: await workspaceFiles(vscode, message.query), selection: selectionContext(vscode) });
            return;
          }
          if (message.type === 'upload') {
            try {
              const saved = writeUpload(folder(), message.name, message.data);
              post({ type: 'uploaded', id: message.id, path: saved, name: path.basename(saved), mime: message.mime || '' });
            } catch (error) {
              post({ type: 'uploadFailed', id: message.id, detail: error && error.message ? error.message : '文件没有传上。' });
            }
            return;
          }
          if (message.type === 'openFile') {
            const root = folder();
            const target = path.resolve(root, message.path || '');
            if (!target.startsWith(root)) {
              return;
            }
            const document = await vscode.workspace.openTextDocument(target);
            await vscode.window.showTextDocument(document, { preview: true });
            return;
          }
          if (message.type === 'selection') {
            post({ type: 'selection', ...selectionContext(vscode) });
          }
        } catch (error) {
          post({ type: 'error', detail: '会话没有读到。' });
        }
      });
      refresh('');
    },
  };

  context.subscriptions.push(vscode.window.registerWebviewViewProvider('helix.chat', provider, {
    webviewOptions: { retainContextWhenHidden: true },
  }));
  context.subscriptions.push(vscode.commands.registerCommand('helix.chat.new', async () => {
    await vscode.commands.executeCommand('helix.chat.focus');
    await createChat();
  }));
  context.subscriptions.push(vscode.commands.registerCommand('helix.chat.focus', async () => {
    await vscode.commands.executeCommand('workbench.view.extension.helix-chat');
  }));
  context.subscriptions.push(vscode.commands.registerCommand('helix.chat.addSelection', async () => {
    await vscode.commands.executeCommand('workbench.view.extension.helix-chat');
    post({ type: 'selection', ...selectionContext(vscode) });
  }));
  setTimeout(() => {
    vscode.commands.executeCommand('workbench.view.extension.helix-chat');
  }, 800);
}

async function workspaceFiles(vscode, query) {
  const folder = workspaceFolder(vscode);
  if (!folder) {
    return [];
  }
  const needle = String(query || '').trim().toLowerCase();
  const names = [];
  const top = await vscode.workspace.fs.readDirectory(vscode.Uri.file(folder));
  for (const [name, type] of top) {
    if (name === '.git' || name === 'node_modules' || name === 'repos') {
      continue;
    }
    const label = type === vscode.FileType.Directory ? name + '/' : name;
    if (!needle || label.toLowerCase().includes(needle)) {
      names.push(label);
    }
  }
  if (needle) {
    const found = await vscode.workspace.findFiles('**/*', '**/{node_modules,target,.git,.venv,repos,dist}/**', 40);
    for (const uri of found) {
      const name = vscode.workspace.asRelativePath(uri, false);
      if (name.toLowerCase().includes(needle) && !names.includes(name)) {
        names.push(name);
      }
    }
  }
  return names.slice(0, 20);
}

function safeName(name) {
  const base = path.basename(String(name || 'file')).replace(/[^\w.\-\u4e00-\u9fff]+/g, '_');
  return (base || 'file').slice(0, 80);
}

function writeUpload(root, name, data) {
  if (!root) {
    throw new Error('这个目录不是一张 issue 的工作区。');
  }
  const bytes = Buffer.from(String(data || ''), 'base64');
  if (bytes.length === 0) {
    throw new Error('文件是空的。');
  }
  if (bytes.length > 8 * 1024 * 1024) {
    throw new Error('文件太大，最多 8MB。');
  }
  const dir = path.join(root, 'scratch', 'uploads');
  fs.mkdirSync(dir, { recursive: true });
  const file = path.resolve(dir, Date.now() + '-' + safeName(name));
  if (!file.startsWith(path.resolve(root) + path.sep)) {
    throw new Error('文件没有传上。');
  }
  fs.writeFileSync(file, bytes);
  return path.relative(root, file);
}

function selectionContext(vscode) {
  const editor = vscode.window.activeTextEditor;
  if (!editor) {
    return { text: '', path: '' };
  }
  const selected = editor.document.getText(editor.selection);
  const relative = vscode.workspace.asRelativePath(editor.document.uri, false);
  const start = editor.selection.start.line + 1;
  const end = editor.selection.end.line + 1;
  if (!selected) {
    return { text: '', path: relative, label: relative };
  }
  return {
    text: `选区 ${relative}:${start}-${end}\n${selected}`,
    path: relative,
    label: `${relative}:${start}-${end}`,
  };
}

module.exports = {
  activate,
  agentsOf,
  conversationsDir,
  follow,
  issueOf,
  loadTranscript,
  modelInformation,
  play,
  renderMessage,
  renderTranscript,
  safeName,
  send,
  writeUpload,
  sessionBase,
};
