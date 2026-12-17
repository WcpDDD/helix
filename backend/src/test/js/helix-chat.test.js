const assert = require('assert');
const fs = require('fs');
const http = require('http');
const os = require('os');
const path = require('path');
const chat = require('../../main/resources/helix-chat/extension.js');

async function main() {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'helix-chat-'));
  const folder = path.join(root, 'issue-277');
  fs.mkdirSync(folder);
  const dir = chat.conversationsDir(folder);
  fs.mkdirSync(path.join(dir, 'issue-277'), { recursive: true });
  fs.writeFileSync(path.join(dir, 'issue-277', 'agent-manager.json'), '{}');
  assert.strictEqual(chat.issueOf(folder), 277);
  assert.deepStrictEqual(chat.agentsOf(dir, 277), ['manager']);
  assert.strictEqual(chat.issueOf(path.join(root, 'mirror')), 0);

  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    if (url.pathname === '/sessions/277/conversations') {
      res.end(JSON.stringify({
        hasMore: false,
        messages: [{ seq: 2, role: 'assistant', status: 'running' }],
      }));
      return;
    }
    if (url.pathname === '/sessions/277/conversations/2/stream') {
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.write(': ping\n\n');
      res.write('event: snapshot\ndata: {"seq":2,"role":"assistant","status":"running","parts":[{"kind":"text","text":"先看一下"},{"kind":"tool","name":"read","status":"running"}]}\n\n');
      res.write('event: text\ndata: {"text":"，测试过了"}\n\n');
      res.write('event: done\ndata: {"status":"done"}\n\n');
      res.end();
      return;
    }
    res.statusCode = 404;
    res.end();
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  process.env.HELIX_SESSION_URL = `http://127.0.0.1:${server.address().port}`;
  try {
    let shown = '';
    const transcript = await chat.play(folder, (text) => {
      shown += text;
    }, { isCancellationRequested: false, onCancellationRequested() {} });
    assert.deepStrictEqual(transcript.heads, [{ agent: 'manager', seq: 2 }]);
    assert.match(shown, /## manager/);
    assert.match(shown, /先看一下/);
    assert.match(shown, /调用 read/);
    assert.match(shown, /，测试过了/);

    const empty = fs.mkdtempSync(path.join(os.tmpdir(), 'helix-chat-empty-'));
    const quiet = path.join(empty, 'issue-8');
    fs.mkdirSync(quiet);
    fs.mkdirSync(chat.conversationsDir(quiet), { recursive: true });
    const none = await chat.loadTranscript(quiet);
    assert.strictEqual(none.markdown, '这张 issue 还没有会话。');
    const uploadRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'helix-upload-'));
    const saved = chat.writeUpload(uploadRoot, '../../图片.png', Buffer.from('png').toString('base64'));
    assert.match(saved, /^scratch\/uploads\/\d+-图片\.png$/);
    assert.strictEqual(fs.readFileSync(path.join(uploadRoot, saved)).toString(), 'png');
    assert.throws(() => chat.writeUpload(uploadRoot, 'empty.txt', ''), /空/);
    assert.strictEqual(chat.modelInformation().id, 'session');
    assert.strictEqual(chat.modelInformation().isUserSelectable, true);
  } finally {
    server.close();
  }
  console.log('helix-chat ok');
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
