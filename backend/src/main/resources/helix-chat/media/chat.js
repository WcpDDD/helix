const vscode = acquireVsCodeApi();

const state = {
  chats: [],
  open: [],
  current: '',
  messages: [],
  model: '',
  busy: false,
  mode: 'agent',
  chips: [],
  history: false,
  error: '',
  issue: 0,
};

const tabs = document.getElementById('tabs');
const transcript = document.getElementById('transcript');
const input = document.getElementById('input');
const send = document.getElementById('send');
const mode = document.getElementById('mode');
const model = document.getElementById('model');
const chips = document.getElementById('chips');
const mentions = document.getElementById('mentions');
const historyPane = document.getElementById('historyPane');
const fileInput = document.getElementById('file');
let mentionFrom = '';
let mentionIndex = 0;

function titleOf(id) {
  const chat = state.chats.find((item) => item.id === id);
  return chat ? chat.title : '新对话';
}

function renderTabs() {
  tabs.replaceChildren();
  for (const id of state.open) {
    const tab = document.createElement('button');
    tab.className = 'tab' + (id === state.current ? ' active' : '');
    const label = document.createElement('span');
    label.textContent = titleOf(id);
    const close = document.createElement('span');
    close.className = 'close';
    close.textContent = '×';
    close.title = '关闭';
    close.addEventListener('click', (event) => {
      event.stopPropagation();
      state.open = state.open.filter((item) => item !== id);
      if (state.current === id) {
        const next = state.open[state.open.length - 1];
        if (next) {
          vscode.postMessage({ type: 'open', id: next });
        } else {
          state.current = '';
          state.messages = [];
          render();
        }
      } else {
        renderTabs();
      }
    });
    tab.append(label, close);
    tab.addEventListener('click', () => vscode.postMessage({ type: 'open', id }));
    tab.addEventListener('dblclick', () => {
      const next = prompt('对话名称', titleOf(id));
      if (next && next.trim()) {
        vscode.postMessage({ type: 'rename', id, title: next.trim() });
      }
    });
    tabs.append(tab);
  }
}

function renderHistory() {
  historyPane.hidden = !state.history;
  historyPane.replaceChildren();
  if (!state.history) {
    return;
  }
  if (state.chats.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    empty.textContent = '还没有对话。';
    historyPane.append(empty);
    return;
  }
  for (const chat of state.chats) {
    const row = document.createElement('button');
    row.className = 'row';
    const name = document.createElement('span');
    name.textContent = chat.title + (chat.busy ? ' · 进行中' : '');
    const drop = document.createElement('span');
    drop.textContent = '删除';
    drop.addEventListener('click', (event) => {
      event.stopPropagation();
      state.open = state.open.filter((item) => item !== chat.id);
      vscode.postMessage({ type: 'remove', id: chat.id });
    });
    row.append(name, drop);
    row.addEventListener('click', () => {
      state.history = false;
      if (!state.open.includes(chat.id)) {
        state.open.push(chat.id);
      }
      vscode.postMessage({ type: 'open', id: chat.id });
    });
    historyPane.append(row);
  }
}

function partText(message, kind) {
  return (message.parts || []).filter((part) => part.kind === kind).map((part) => part.text || '').join('');
}

function toolArg(part) {
  const raw = part.arguments || '';
  try {
    const parsed = JSON.parse(raw);
    return parsed.path || parsed.command || parsed.pattern || raw;
  } catch (error) {
    return raw;
  }
}

function renderMessage(message) {
  const box = document.createElement('article');
  box.className = 'msg ' + message.role;
  if (message.role === 'user') {
    const bubble = document.createElement('div');
    bubble.className = 'bubble';
    bubble.textContent = partText(message, 'text');
    box.append(bubble);
    for (const part of message.parts || []) {
      if (part.kind === 'context' && part.text) {
        const note = document.createElement('div');
        note.className = 'context';
        note.textContent = part.text.split('\n')[0];
        box.append(note);
      }
    }
    return box;
  }
  const thinking = partText(message, 'thinking');
  if (thinking) {
    const block = document.createElement('div');
    block.className = 'thinking';
    block.textContent = thinking;
    box.append(block);
  }
  for (const part of message.parts || []) {
    if (part.kind === 'text' && part.text) {
      const body = document.createElement('div');
      body.className = 'body';
      body.innerHTML = renderMarkdown(part.text);
      box.append(body);
    } else if (part.kind === 'tool') {
      const card = document.createElement('div');
      card.className = 'tool';
      const head = document.createElement('header');
      const name = document.createElement('span');
      name.className = 'name';
      name.textContent = part.name || '工具';
      const arg = document.createElement('span');
      arg.className = 'arg';
      arg.textContent = toolArg(part);
      const status = document.createElement('span');
      status.className = 'spin';
      status.textContent = part.status === 'running' ? '…' : '';
      head.append(name, arg, status);
      const detail = document.createElement('pre');
      detail.textContent = (part.arguments || '') + (part.observation ? '\n\n' + part.observation : '');
      head.addEventListener('click', () => card.classList.toggle('open'));
      if (arg.textContent && /\.[A-Za-z0-9]+$/.test(String(arg.textContent).split(/\s/)[0])) {
        arg.addEventListener('click', (event) => {
          event.stopPropagation();
          vscode.postMessage({ type: 'openFile', path: String(arg.textContent).split(/\s/)[0] });
        });
      }
      card.append(head, detail);
      box.append(card);
    } else if (part.kind === 'file') {
      const link = document.createElement('div');
      link.className = 'file';
      link.textContent = part.name || part.path || '';
      link.addEventListener('click', () => vscode.postMessage({ type: 'openFile', path: part.path || part.name }));
      box.append(link);
    }
  }
  if (message.status === 'running' && !(message.parts || []).length) {
    const wait = document.createElement('div');
    wait.className = 'thinking';
    wait.textContent = '正在处理';
    box.append(wait);
  }
  if (message.status === 'failed') {
    const failed = document.createElement('div');
    failed.className = 'failed';
    failed.textContent = '这轮没有完成。';
    box.append(failed);
  }
  return box;
}

transcript.addEventListener('click', (event) => {
  const link = event.target.closest('a[data-path]');
  if (!link) {
    return;
  }
  event.preventDefault();
  vscode.postMessage({ type: 'openFile', path: link.getAttribute('data-path') });
});

function renderTranscript() {
  const stick = transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight < 48;
  transcript.replaceChildren();
  if (state.error) {
    const error = document.createElement('div');
    error.className = 'error';
    error.textContent = state.error;
    transcript.append(error);
  }
  if (!state.current || state.messages.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    empty.innerHTML = '<h2>在这个工作区里改</h2><div>可以同时开多路对话。每一路都在这张 issue 的目录里执行。</div>';
    const suggest = document.createElement('div');
    suggest.className = 'suggest';
    for (const text of ['看一下这个工作区里有什么', '解释当前打开的文件', '按我接下来的说明改代码']) {
      const button = document.createElement('button');
      button.textContent = text;
      button.addEventListener('click', () => {
        input.value = text;
        input.focus();
      });
      suggest.append(button);
    }
    empty.append(suggest);
    transcript.append(empty);
  } else {
    for (const message of state.messages) {
      transcript.append(renderMessage(message));
    }
  }
  if (stick) {
    transcript.scrollTop = transcript.scrollHeight;
  }
}

function renderChips() {
  chips.replaceChildren();
  state.chips.forEach((chip, index) => {
    const item = document.createElement('span');
    item.className = 'chip' + (chip.failed ? ' failed' : '');
    if (chip.preview) {
      const image = document.createElement('img');
      image.src = chip.preview;
      image.alt = '';
      item.append(image);
    }
    item.append(document.createTextNode(chip.pending ? '正在上传 ' + (chip.label || '文件') : (chip.label || chip.path || '选区')));
    const close = document.createElement('button');
    close.className = 'icon';
    close.textContent = '×';
    close.addEventListener('click', () => {
      state.chips.splice(index, 1);
      renderChips();
    });
    item.append(close);
    chips.append(item);
  });
}

function render() {
  renderTabs();
  renderHistory();
  renderTranscript();
  renderChips();
  model.textContent = state.model || '';
  mode.textContent = state.mode === 'ask' ? 'Ask' : 'Agent';
  send.textContent = state.busy ? '■' : '↑';
  send.classList.toggle('stop', state.busy);
  send.title = state.busy ? '停止' : '发送';
}

function applyEvent(message) {
  if (message.id !== state.current) {
    return;
  }
  const target = state.messages.find((item) => item.seq === message.seq);
  if (!target) {
    return;
  }
  if (message.event === 'snapshot') {
    Object.assign(target, message.data);
  } else if (message.event === 'text' || message.event === 'thinking') {
    target.parts = target.parts || [];
    const last = target.parts[target.parts.length - 1];
    if (last && last.kind === message.event) {
      last.text = (last.text || '') + (message.data.text || '');
    } else {
      target.parts.push({ kind: message.event, text: message.data.text || '' });
    }
  } else if (message.event === 'tool') {
    target.parts = target.parts || [];
    const existing = target.parts.find((part) => part.kind === 'tool' && part.id === message.data.id);
    if (existing) {
      Object.assign(existing, message.data);
    } else {
      target.parts.push(message.data);
    }
  } else if (message.event === 'file') {
    target.parts = target.parts || [];
    target.parts.push(message.data);
  } else if (message.event === 'done') {
    target.status = message.data.status || 'done';
    state.busy = false;
  }
  renderTranscript();
  render();
}

async function submit() {
  if (state.busy) {
    vscode.postMessage({ type: 'stop', id: state.current });
    return;
  }
  if (state.chips.some((chip) => chip.pending)) {
    return;
  }
  let text = input.value.trim();
  if (!text && state.chips.length > 0) {
    text = '看一下这些附件。';
  }
  if (!text) {
    return;
  }
  const context = state.chips.map((chip) => chip.text).filter(Boolean).join('\n\n');
  const files = state.chips.filter((chip) => chip.path && !chip.path.endsWith('/')).map((chip) => ({
    path: chip.path,
    name: chip.label || chip.path,
  }));
  if (!state.current) {
    vscode.postMessage({ type: 'create' });
    state.pending = { text, context, files, mode: state.mode };
    input.value = '';
    state.chips = [];
    render();
    return;
  }
  input.value = '';
  state.chips = [];
  state.busy = true;
  render();
  vscode.postMessage({ type: 'send', id: state.current, text, mode: state.mode, context, files });
}

function openFiles(query) {
  mentionFrom = query == null ? 'button' : 'input';
  mentionIndex = 0;
  mentions.hidden = false;
  mentions.replaceChildren();
  const waiting = document.createElement('div');
  waiting.className = 'empty';
  waiting.textContent = '正在列出文件…';
  mentions.append(waiting);
  vscode.postMessage({ type: 'files', query: query || '' });
}

function chooseMention(item) {
  if (item.selection) {
    state.chips.push({
      label: item.label,
      path: item.path || '',
      text: item.text,
    });
  } else if (mentionFrom === 'input') {
    const at = input.value.lastIndexOf('@');
    input.value = (at >= 0 ? input.value.slice(0, at) : input.value) + item.label + ' ';
    state.chips.push({ label: item.label, path: item.path || item.label, text: (item.path && item.path.endsWith('/') ? '目录 ' : '文件 ') + item.label });
  } else {
    state.chips.push({ label: item.label, path: item.path || item.label, text: (item.path && item.path.endsWith('/') ? '目录 ' : '文件 ') + item.label });
  }
  mentions.hidden = true;
  mentionFrom = '';
  renderChips();
  input.focus();
}

function readFile(file) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = String(reader.result || '');
      const comma = result.indexOf(',');
      resolve(comma >= 0 ? result.slice(comma + 1) : result);
    };
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}

async function uploadFiles(list) {
  for (const file of list) {
    if (!file) {
      continue;
    }
    const id = Date.now().toString(36) + Math.random().toString(36).slice(2);
    state.chips.push({ id, label: file.name || '文件', pending: true });
    renderChips();
    try {
      const data = await readFile(file);
      const chip = state.chips.find((item) => item.id === id);
      if (chip && file.type && file.type.startsWith('image/')) {
        chip.preview = 'data:' + file.type + ';base64,' + data;
        renderChips();
      }
      vscode.postMessage({ type: 'upload', id, name: file.name || '文件', mime: file.type || '', data });
    } catch (error) {
      const chip = state.chips.find((item) => item.id === id);
      if (chip) {
        chip.pending = false;
        chip.failed = true;
        chip.label = '没有读到文件';
      }
      renderChips();
    }
  }
}

document.getElementById('new').addEventListener('click', () => vscode.postMessage({ type: 'create' }));
document.getElementById('history').addEventListener('click', () => {
  state.history = !state.history;
  renderHistory();
});
document.getElementById('attach').addEventListener('click', () => openFiles(''));
document.getElementById('upload').addEventListener('click', () => fileInput.click());
fileInput.addEventListener('change', () => {
  uploadFiles(fileInput.files);
  fileInput.value = '';
});
const composer = document.querySelector('.composer');
composer.addEventListener('dragover', (event) => {
  if (event.dataTransfer && [...event.dataTransfer.types].includes('Files')) {
    event.preventDefault();
  }
});
composer.addEventListener('drop', (event) => {
  if (!event.dataTransfer || event.dataTransfer.files.length === 0) {
    return;
  }
  event.preventDefault();
  uploadFiles(event.dataTransfer.files);
});
mode.addEventListener('click', () => {
  state.mode = state.mode === 'agent' ? 'ask' : 'agent';
  render();
});
send.addEventListener('click', submit);
input.addEventListener('paste', (event) => {
  const files = event.clipboardData && event.clipboardData.files;
  if (!files || files.length === 0) {
    return;
  }
  event.preventDefault();
  uploadFiles(files);
});
input.addEventListener('keydown', (event) => {
  const buttons = mentions.hidden ? [] : [...mentions.querySelectorAll('button')];
  if (!mentions.hidden && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
    event.preventDefault();
    mentionIndex = event.key === 'ArrowDown'
      ? Math.min(buttons.length - 1, mentionIndex + 1)
      : Math.max(0, mentionIndex - 1);
    buttons.forEach((button, index) => button.classList.toggle('active', index === mentionIndex));
    return;
  }
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault();
    if (!mentions.hidden && buttons[mentionIndex]) {
      buttons[mentionIndex].click();
      return;
    }
    submit();
  }
  if (event.key === 'Escape') {
    mentions.hidden = true;
  }
});
input.addEventListener('input', () => {
  const value = input.value;
  const at = value.lastIndexOf('@');
  if (at < 0 || /\s/.test(value.slice(at + 1))) {
    if (mentionFrom === 'input') {
      mentions.hidden = true;
    }
    return;
  }
  openFiles(value.slice(at + 1));
});

window.addEventListener('message', (event) => {
  const message = event.data || {};
  if (message.type === 'state') {
    state.chats = message.chats || [];
    state.current = message.current || '';
    state.messages = message.messages || [];
    state.model = message.model || '';
    state.busy = !!message.busy;
    state.issue = message.issue || 0;
    state.error = message.error || '';
    if (state.current && !state.open.includes(state.current)) {
      state.open.push(state.current);
    }
    state.open = state.open.filter((id) => state.chats.some((chat) => chat.id === id));
    if (state.pending && state.current) {
      const pending = state.pending;
      state.pending = null;
      vscode.postMessage({
        type: 'send',
        id: state.current,
        text: pending.text,
        mode: pending.mode,
        context: pending.context,
        files: pending.files,
      });
      state.busy = true;
    }
    render();
    return;
  }
  if (message.type === 'event') {
    applyEvent(message);
    return;
  }
  if (message.type === 'files') {
    mentions.replaceChildren();
    const choices = [];
    if (message.selection && message.selection.text) {
      choices.push({
        label: message.selection.label || '当前选区',
        selection: true,
        path: message.selection.path || '',
        text: message.selection.text,
      });
    }
    for (const item of message.items || []) {
      choices.push({ label: item, path: item });
    }
    if (choices.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = '没有匹配的文件。';
      mentions.append(empty);
      mentions.hidden = false;
      return;
    }
    choices.forEach((choice, index) => {
      const button = document.createElement('button');
      button.textContent = choice.selection ? '当前选区 · ' + choice.label : choice.label;
      button.classList.toggle('active', index === 0);
      button.addEventListener('click', () => chooseMention(choice));
      mentions.append(button);
    });
    mentionIndex = 0;
    mentions.hidden = false;
    return;
  }
  if (message.type === 'uploaded') {
    const chip = state.chips.find((item) => item.id === message.id);
    if (chip) {
      chip.pending = false;
      chip.path = message.path;
      chip.label = message.name || message.path;
      chip.upload = true;
      chip.text = '上传文件 ' + message.path;
    }
    renderChips();
    return;
  }
  if (message.type === 'uploadFailed') {
    const chip = state.chips.find((item) => item.id === message.id);
    if (chip) {
      chip.pending = false;
      chip.failed = true;
      chip.label = message.detail || '文件没有传上。';
      chip.text = '';
    }
    state.error = message.detail || '文件没有传上。';
    render();
    return;
  }
  if (message.type === 'selection') {
    if (message.text || message.path) {
      state.chips.push({
        label: message.label || message.path || '选区',
        path: message.path || '',
        text: message.text || ('文件 ' + message.path),
      });
      renderChips();
    }
    input.focus();
    return;
  }
  if (message.type === 'error') {
    state.error = message.detail || '会话没有读到。';
    renderTranscript();
  }
});

vscode.postMessage({ type: 'ready' });
render();
