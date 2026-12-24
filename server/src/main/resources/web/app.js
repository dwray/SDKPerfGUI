'use strict';

const $ = (selector, root = document) => root.querySelector(selector);

/** Creates an element. Text always goes in as text, never as markup. */
function h(tag, props = {}, ...children) {
  const el = Object.assign(document.createElement(tag), props);
  el.append(...children.filter(c => c != null));
  return el;
}

function svg(tag, attributes, ...children) {
  const el = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [k, v] of Object.entries(attributes)) el.setAttribute(k, v);
  el.append(...children);
  return el;
}

const count = n => n.toLocaleString();
const rate = n => (n > 0 && n < 10 ? n.toFixed(1) : Math.round(n).toLocaleString());

// ---- settings: what they are called and when they matter ----

const isMqtt = s => s.protocol === 'MQTT' || s.protocol === 'MQTT5';
const isMqtt5 = s => s.protocol === 'MQTT5';
const isRest = s => s.protocol === 'REST';
const isJcsmp = s => s.protocol === 'JCSMP';
const publishes = s => s.role !== 'SUBSCRIBER';
const subscribes = s => s.role !== 'PUBLISHER';
const listens = s => isRest(s) && subscribes(s);
const restPublisher = s => isRest(s) && publishes(s);
const usesQueue = s => s.fromQueue && isJcsmp(s) && subscribes(s);
const createsQueue = s => usesQueue(s) && s.provisionQueue && !s.browse;
const wantsWill = s => isMqtt(s) && !!s.willTopic;

const ROLES = { PUBLISHER: 'Publisher', SUBSCRIBER: 'Subscriber', BOTH: 'Publisher and subscriber' };
const PROTOCOLS = { JCSMP: 'Solace (JCSMP)', MQTT: 'MQTT 3.1.1', MQTT5: 'MQTT 5', REST: 'REST' };
const CLIENT_NAMES = { JCSMP: '', MQTT: 'MQTT ', MQTT5: 'MQTT 5 ', REST: 'REST ' };
const COS = { 1: '1', 2: '2', 3: '3', 0: 'API default' };
const QOS = { 0: '0', 1: '1', 2: '2' };

// [title, settings, notes]. A setting is [name, label, type, when it applies, when it is overruled by another]; an object as type is a list of choices,
// and a label can depend on the settings. A note is [text, when it applies].
const GROUPS = [
  ['Client', [
    ['role', 'Role', ROLES],
    ['protocol', 'Protocol', PROTOCOLS],
    ['connections', 'Connections', 'number', s => !listens(s)],
    ['durationSeconds', 'Stop after (seconds)', 'number'],
  ]],
  ['Connection', [
    ['host', 'Broker address', 'text', s => !listens(s)],
    ['mqttPort', 'MQTT port', 'number', isMqtt],
    ['restPort', 'REST port', 'number', s => isRest(s) && publishes(s)],
    ['restListenPorts', 'Listen on ports', 'text', listens],
    ['vpn', 'Message VPN', 'text', s => !listens(s)],
    ['username', 'Username', 'text', s => !listens(s)],
    ['password', 'Password', 'password', s => !listens(s)],
    ['tls', 'Use TLS', 'checkbox', s => !listens(s)],
    ['retries', 'Connection retries', 'number', s => !listens(s)],
  ]],
  ['Queue depths (optional)', [
    ['adminUrl', 'Admin address', 'text', s => s.shared],
    ['adminUsername', 'Admin username', 'text', s => s.shared],
    ['adminPassword', 'Admin password', 'password', s => s.shared],
  ], [
    ['The app reads how many messages wait in each queue from the broker’s admin interface, such as http://localhost:8080. It changes nothing there, so a read-only user is enough.', s => s.shared],
  ]],
  ['Topic and delivery', [
    ['fromQueue', 'Receive from a queue', 'checkbox', s => subscribes(s) && isJcsmp(s)],
    ['queue', 'Queue name', 'text', usesQueue],
    ['browse', 'Browse without consuming', 'checkbox', usesQueue],
    ['provisionQueue', 'Create and remove queue', 'checkbox', s => usesQueue(s) && !s.browse],
    ['exclusiveQueue', 'Exclusive queue', 'checkbox', createsQueue],
    ['topic', s => usesQueue(s) && !publishes(s) ? 'Queue subscribes to' : 'Topic', 'text',
      s => !listens(s) && (publishes(s) || !usesQueue(s) || createsQueue(s))],
    ['delivery', 'Delivery', { DIRECT: 'Direct', PERSISTENT: 'Persistent (guaranteed)' }, s => !isMqtt(s) && !listens(s) && !usesQueue(s)],
  ], [
    ['MQTT wildcards are + for one level and # for the rest.', s => isMqtt(s) && subscribes(s)],
  ]],
  ['MQTT', [
    ['qos', 'Quality of service', QOS, isMqtt],
    ['mqttRetain', 'Retain messages', 'checkbox', s => isMqtt(s) && publishes(s)],
    ['cleanSession', s => isMqtt5(s) ? 'Clean start' : 'Clean session', 'checkbox', isMqtt],
    ['sessionExpirySeconds', 'Session expiry (seconds)', 'number', isMqtt5],
    ['receiveMaximum', 'Receive maximum', 'number', isMqtt5],
    ['maxPacketSize', 'Maximum packet (bytes)', 'number', isMqtt5],
    ['willTopic', 'Will topic', 'text', isMqtt],
    ['willSize', 'Will size (bytes)', 'number', wantsWill],
    ['willQos', 'Will quality of service', QOS, wantsWill],
    ['willRetain', 'Retain will message', 'checkbox', wantsWill],
    ['willExpirySeconds', 'Will expiry (seconds)', 'number', s => isMqtt5(s) && wantsWill(s)],
    ['willContentType', 'Will content type', 'text', s => isMqtt5(s) && wantsWill(s)],
  ], [
    ['The broker keeps the last retained message on a topic for later subscribers. Retain must be enabled on the broker, and often is not.',
      s => isMqtt(s) && ((s.mqttRetain && publishes(s)) || (s.willTopic && s.willRetain))],
    ['The broker sends the will message if this client is cut off without saying goodbye. Cut Off on its card does that; Stop does not.', wantsWill],
  ]],
  ['REST', [
    ['restClientMode', 'REST client', { HttpClient: 'HttpClient', Socket: 'Socket' }, restPublisher],
    ['restChunked', 'Chunked encoding', 'checkbox', restPublisher],
    ['restReplyWaitMs', 'Reply wait (ms)', 'number', restPublisher],
    ['restToken', 'Bearer token', 'password', restPublisher],
    ['restResponses', 'Answer with', 'text', listens],
  ], [
    ['This client waits for the broker to call it. The broker needs a REST delivery point that sends to its listening ports on this computer.', listens],
    ['Answers are pairs of a status code and a percentage. For example, 200,90,500,10 fails one message in ten. Empty means always 200.', listens],
  ]],
  ['Publishing', [
    ['maxRate', 'Maximum rate', 'checkbox', publishes],
    ['messageRate', 'Messages per second', 'number', publishes, s => s.maxRate],
    ['messageCount', 'Messages to send', 'number', s => publishes(s) && !(s.durationSeconds > 0)],
    ['messageSize', 'Message size (bytes)', 'number', publishes],
    ['cos', 'Class of service', COS, s => publishes(s) && !isMqtt(s)],
    ['deliverToOne', 'Deliver to one', 'checkbox', s => publishes(s) && isJcsmp(s)],
    ['requestReply', 'Request replies', 'checkbox', publishes],
    ['xmlPayload', 'XML payload', 'checkbox', s => publishes(s) && isJcsmp(s)],
  ], [
    ['At the maximum rate, a fixed number of messages is soon sent. For a longer test, raise it or set a time in Stop after.',
      s => publishes(s) && s.maxRate && !(s.durationSeconds > 0)],
    ['At the maximum rate, latency mostly shows how long messages wait their turn. Set a rate to measure the broker.',
      s => publishes(s) && s.maxRate && s.latency],
  ]],
  ['Subscribing', [
    ['subscriberDelayMs', 'Delay per message (ms)', 'number', subscribes],
    ['deliverAlways', 'Deliver always', 'checkbox', s => subscribes(s) && !usesQueue(s) && isJcsmp(s)],
    ['replyMode', 'Reply to requests', 'checkbox', subscribes],
    ['callbackOnReactor', 'Callback on reactor thread', 'checkbox', s => subscribes(s) && isJcsmp(s)],
  ]],
  ['Measurement and output', [
    ['latency', 'Measure latency', 'checkbox'],
    ['latencyStats', 'Averages and percentiles', 'checkbox', s => s.latency],
    ['latencyWarmupSeconds', 'Warm-up (seconds)', 'number', s => s.latency],
    ['latencyGranularity', 'Granularity', 'number', s => s.latency],
    ['latencyBuckets', 'Buckets', 'number', s => s.latency],
    ['orderCheck', 'Check order and loss', 'checkbox'],
    ['showMessages', 'Show messages in log', 'checkbox'],
    ['quiet', 'Quiet log', 'checkbox'],
  ], [
    ['The publisher numbers its messages, and the subscriber looks for any that are missing, repeated or out of order. Turn this on for both.', s => s.orderCheck],
  ]],
];

// ---- talking to the backend ----

let scenario = { defaults: {}, clients: [] };
let statuses = {};

async function api(method, path, body) {
  let response;
  try {
    response = await fetch('/api/' + path, { method, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new Error('SDKPerf GUI is not responding.');
  }
  const data = await response.json();
  if (!response.ok) throw new Error(data.error);
  return data;
}

function notify(message) {
  $('#notice span').textContent = message || '';
  $('#notice').hidden = !message;
}

/** Runs an action from a button and shows any problem at the top of the page. */
const act = action => async () => {
  notify('');
  try {
    await action();
  } catch (e) {
    notify(e.message);
    scrollTo({ top: 0, behavior: 'smooth' });
  }
};

async function refresh() {
  scenario = await api('GET', 'scenario');
  statuses = await api('GET', 'status');
  render();
}

const effective = client => ({ ...scenario.defaults, ...client.settings });
const active = id => ['STARTING', 'RUNNING', 'STOPPING'].includes(statuses[id]?.state);

// ---- scenarios ----

/** The open scenario, or null for the user's own clients. The backend holds the choice, so a reload keeps it. */
let open = null;

const shown = () => scenario.clients.filter(c => (c.demo ?? null) === (open?.id ?? null));
const named = prefix => shown().filter(c => c.name.startsWith(prefix));
const running = prefix => named(prefix).filter(c => statuses[c.id]?.state === 'RUNNING');
const stopped = prefix => named(prefix).filter(c => !active(c.id));
const busiest = prefix => running(prefix).filter(c => statuses[c.id].receivedRate > 0)
  .sort((a, b) => statuses[b.id].receivedRate - statuses[a.id].receivedRate)[0];

const stopClient = client => api('POST', `clients/${client.id}/stop`);
const startClient = client => api('POST', `clients/${client.id}/start`);

async function addAndStart(client) {
  const added = await api('POST', 'clients', client);
  await refresh();
  await startClient(added);
}

async function untilStopped(ids) {
  while (ids.some(active)) {
    await new Promise(resolve => setTimeout(resolve, 200));
    statuses = await api('GET', 'status');
  }
}

async function restartWith(client, changes) {
  if (active(client.id)) await stopClient(client);
  statuses = await api('GET', 'status');
  await untilStopped([client.id]);
  await api('PUT', 'clients/' + client.id, { name: client.name, settings: { ...client.settings, ...changes } });
  await refresh();
  await startClient(client);
}

async function openScenario(next) {
  const busy = scenario.clients.map(c => c.id).filter(active);
  if (busy.length) {
    if (!confirm('Changing scenario stops the clients that are running. Continue?')) return;
    await api('POST', 'stop');
    await untilStopped(busy);
  }
  await api('PUT', 'demo', next ? { name: next.id, clients: next.clients() } : {});
  history.length = 0;
  depths.length = 0;
  open = next;
  await refresh();
}

function renderScenario() {
  $('#scenarios').replaceChildren(...[null, ...SCENARIOS].map(s => {
    const button = h('button', { textContent: s ? s.title : 'My Clients', onclick: act(() => openScenario(s)) });
    button.setAttribute('aria-pressed', s === open);
    return button;
  }));
  $('#scenario').hidden = !open;
  // beside the scenario's title these stay in view; choosing a scenario again resets it, so it needs no Remove All
  $(open ? '#intro .actions' : '#client-actions').append($('#run-all'));
  $('#intro').hidden = !open;
  $('#keep').hidden = !open;
  $('#remove-all').hidden = !!open;
  if (!open) return;
  $('#scenario-title').textContent = open.title;
  $('#scenario-text').textContent = open.text;
  $('#tries').replaceChildren(...open.tries.map(([label, hint, action, usable]) => {
    let working = false;
    const button = h('button', { textContent: label, onclick: act(async () => {
      working = true;
      update();
      try { await action(); } finally { working = false; }
    }) });
    button.usable = () => !working && !!(usable ? usable() : shown().some(c => active(c.id)));
    return h('div', {}, button, h('span', { textContent: hint }));
  }));
  drawFlow();
}

/** Solace wildcards (* for one level or its end, > for the rest) and MQTT's (+ and #). */
function matches(subscription, topic) {
  const want = subscription.split('/'), have = topic.split('/');
  for (let i = 0; i < want.length; i++) {
    if ((want[i] === '>' || want[i] === '#') && i === want.length - 1) return have.length > i || want[i] === '#';
    if (have[i] === undefined) return false;
    if (want[i] === '+') continue;
    if (want[i].endsWith('*') ? !have[i].startsWith(want[i].slice(0, -1)) : want[i] !== have[i]) return false;
  }
  return want.length === have.length;
}

let flowLines = [];

/** Publishers, topics, queues and subscribers from left to right, worked out from the clients themselves. */
function drawFlow() {
  const columns = [[], [], [], []], nodes = new Map(), edges = [], sources = [];
  const node = (column, key, title, detail) => {
    if (!nodes.has(key)) {
      const el = h('div', { className: 'node ' + ['client', 'topic', 'queue', 'client'][column] }, h('b', { textContent: title }), h('span', { textContent: detail }));
      nodes.set(key, el);
      columns[column].push(el);
    }
    return nodes.get(key);
  };
  const clients = shown().map(c => ({ id: c.id, name: c.name, s: effective(c) }));
  for (const { id, name, s } of clients.filter(c => publishes(c.s))) {
    edges.push([node(0, 'p' + id, name, 'Publisher'), node(1, 't' + s.topic, s.topic, 'Topic'), [id]]);
    sources.push({ id, topic: s.topic });
  }
  // the broker sends a will message when the client has gone, so it never counts as live
  for (const { id, name, s } of clients.filter(c => wantsWill(c.s))) {
    edges.push([publishes(s) ? nodes.get('p' + id) : node(0, 'p' + id, name, 'Client with a will'),
      node(1, 't' + s.willTopic, s.willTopic, 'Will topic, if cut off'), [null]]);
    sources.push({ id: null, topic: s.willTopic });
  }
  for (const { id, name, s } of clients.filter(c => subscribes(c.s))) {
    const direct = !usesQueue(s);
    const to = node(3, 's' + id, name, direct ? 'Subscribes to ' + s.topic : 'Subscriber');
    const via = direct ? to : node(2, 'q' + s.queue, s.queue, 'Queue on ' + s.topic);
    if (!direct) edges.push([via, to, [id]]);
    for (const p of sources.filter(p => matches(s.topic, p.topic))) {
      const from = nodes.get('t' + p.topic);
      const known = edges.find(e => e[0] === from && e[1] === via);
      if (!known) edges.push([from, via, direct ? [p.id, id] : [p.id]]);
    }
  }
  const lines = svg('svg', { 'aria-hidden': 'true' });
  const flow = $('#flow');
  const inner = h('div', { className: 'columns' }, ...columns.filter(c => c.length).map(c => h('div', {}, ...c)));
  inner.prepend(lines);
  flow.replaceChildren(inner);
  flow.setAttribute('aria-label', clients.map(c => c.name + ': ' + facts(c.s)).join('. '));
  const box = inner.getBoundingClientRect();
  flowLines = edges.map(([from, to, ids]) => {
    const a = from.getBoundingClientRect(), b = to.getBoundingClientRect();
    const x1 = a.right - box.left, y1 = a.top + a.height / 2 - box.top, x2 = b.left - box.left - 2, y2 = b.top + b.height / 2 - box.top;
    const mid = (x1 + x2) / 2;
    const line = svg('g', { class: 'edge' }, svg('path', { d: `M${x1},${y1} C${mid},${y1} ${mid},${y2} ${x2},${y2}` }),
      svg('path', { d: `M${x2 - 7},${y2 - 5} L${x2},${y2} L${x2 - 7},${y2 + 5}` }));
    lines.append(line);
    return { line, ids };
  });
  updateFlow();
}

function updateFlow() {
  for (const { line, ids } of flowLines) line.classList.toggle('live', ids.every(id => statuses[id]?.state === 'RUNNING'));
  for (const button of document.querySelectorAll('#tries button')) button.disabled = !button.usable();
}

// not just when the window changes: the page's scrollbar coming or going moves the boxes too
let flowWidth;
new ResizeObserver(([entry]) => {
  if (open && entry.contentRect.width !== flowWidth) drawFlow();
  flowWidth = entry.contentRect.width;
}).observe($('#flow'));
document.fonts.ready.then(() => { if (open) drawFlow(); });

// ---- page ----

const cards = new Map();   // client id -> the parts of its card that change
const history = [];        // totals for the chart
const HISTORY_MS = 120_000;

function render() {
  const demo = scenario.clients.find(c => c.demo)?.demo;
  open = SCENARIOS.find(s => s.id === demo) ?? null;
  renderScenario();
  const d = scenario.defaults;
  $('#shared').replaceChildren(...[
    ['Broker', d.host], ['Message VPN', d.vpn], ['Username', d.username],
    ['Topic', d.topic],
    ['Protocol', PROTOCOLS[d.protocol]],
  ].map(([label, value]) => h('div', {}, h('dt', { textContent: label }), h('dd', { textContent: value }))));

  const clients = shown();
  const wanted = new Set(clients.map(c => c.id));
  for (const id of cards.keys()) if (!wanted.has(id)) cards.delete(id);
  $('#cards').replaceChildren(...clients.map(client => {
    const card = buildCard(client, cards.get(client.id)?.rates ?? []);
    cards.set(client.id, card);
    return card.root;
  }));
  $('#empty').hidden = clients.length > 0;
  update();
}

function facts(s) {
  const parts = [PROTOCOLS[s.protocol]];
  if (listens(s)) {
    parts.push('listening on ' + s.restListenPorts);
  } else {
    if (publishes(s) || !usesQueue(s)) parts.push('topic ' + s.topic);
    if (usesQueue(s)) parts.push('queue ' + s.queue + (createsQueue(s) ? ' subscribed to ' + s.topic : s.browse ? ', browsing' : ''));
    parts.push(isMqtt(s) ? 'QoS ' + s.qos + (s.mqttRetain && publishes(s) ? ', retained' : '') : usesQueue(s) ? 'persistent' : s.delivery.toLowerCase());
  }
  if (wantsWill(s)) parts.push('will on ' + s.willTopic);
  if (publishes(s)) parts.push(s.maxRate ? `maximum rate, ${count(s.messageSize)} bytes each` : `${count(s.messageRate)}/s of ${count(s.messageSize)} bytes`);
  if (subscribes(s) && s.subscriberDelayMs > 0) parts.push(`${s.subscriberDelayMs} ms delay`);
  if (s.connections > 1) parts.push(`${s.connections} connections`);
  if (s.durationSeconds > 0) parts.push(`stops after ${s.durationSeconds} s`);
  return parts.join(' · ');
}

function buildCard(client, rates) {
  const s = effective(client);
  const id = client.id;
  const c = { client, rates };
  const figure = (label, key) => {
    c[key] = h('div', { className: 'number' });
    c[key + 'Rate'] = h('span', { className: 'muted' });
    return h('div', {}, h('div', { className: 'muted', textContent: label }), c[key], c[key + 'Rate']);
  };
  const link = (text, action) => h('button', { className: 'small', textContent: text, onclick: act(action) });

  c.status = h('span', { className: 'status' });
  c.why = h('p', { className: 'why' });
  c.outcome = h('div', { className: 'outcome' });
  c.checks = h('div', { className: 'checks' });
  c.histogram = h('div', { className: 'histogram' });
  c.spark = svg('svg', { class: 'spark', viewBox: '0 0 100 36', preserveAspectRatio: 'none', 'aria-hidden': 'true' });
  c.run = h('button', { className: 'run', onclick: act(async () => {
    await api('POST', `clients/${id}/${active(id) ? 'stop' : 'start'}`);
    statuses = await api('GET', 'status');
    update();
  }) });
  c.will = wantsWill(s);
  c.force = link(c.will ? 'Cut Off' : 'Force Stop', async () => {
    if (c.will || confirm('Force this client to stop? Its final results will be lost.')) {
      await api('POST', `clients/${id}/kill`);
    }
  });
  c.edit = link('Edit', () => editClient(id));
  c.remove = link('Remove', async () => { await api('DELETE', 'clients/' + id); await refresh(); });

  c.root = h('article', { className: 'card' },
    h('header', {}, h('div', {}, h('h3', { textContent: client.name }), h('span', { className: 'tag ' + s.role, textContent: ROLES[s.role] })), c.status),
    h('p', { className: 'muted facts', textContent: facts(s) }),
    h('div', { className: 'counts' },
      publishes(s) || s.replyMode ? figure('Sent', 'sent') : null,
      subscribes(s) || s.requestReply ? figure('Received', 'received') : null),
    c.spark, c.why, c.checks, c.histogram, c.outcome,
    h('footer', {}, h('div', { className: 'runs' }, c.run, c.force), link('Log', () => openLog(id)), link('Command', () => openCommand(id)), c.edit,
      link('Duplicate', async () => { await api('POST', `clients/${id}/duplicate`); await refresh(); }), c.remove));
  return c;
}

const STATE_NAMES = { STARTING: 'Connecting', RUNNING: 'Running', STOPPING: 'Stopping', STOPPED: 'Stopped', FAILED: 'Failed' };

function update() {
  for (const [id, c] of cards) {
    const st = statuses[id];
    if (!st) continue;
    c.status.textContent = STATE_NAMES[st.state];
    c.status.className = 'status ' + st.state;
    c.run.textContent = active(id) ? 'Stop' : 'Start';
    c.run.disabled = st.state === 'STOPPING';
    if (st.state === 'STOPPING') c.stoppingSince ??= Date.now(); else c.stoppingSince = null;
    // a clean stop takes a few seconds while SDKPerf drains messages
    c.force.hidden = !(c.will && st.state === 'RUNNING') && !(c.stoppingSince && Date.now() - c.stoppingSince > 6000);
    c.edit.disabled = c.remove.disabled = active(id);
    c.edit.title = c.remove.title = active(id) ? 'Stop this client first' : '';
    for (const key of ['sent', 'received']) {
      if (c[key]) {
        c[key].textContent = count(st[key]);
        c[key + 'Rate'].textContent = active(id) ? rate(st[key + 'Rate']) + ' per second' : '';
      }
    }
    c.why.hidden = !st.error;
    c.why.textContent = st.error || '';
    drawChecks(c, st);
    drawLatency(c, st.latency);
    drawOutcome(c, st);
    drawSpark(c, active(id));
  }
  const clients = shown();
  const busy = clients.filter(c => active(c.id)).length;
  $('#running').textContent = clients.length ? `${busy} of ${clients.length} running` : '';
  $('#start-all').disabled = busy === clients.length;
  $('#stop-all').disabled = busy === 0;
  $('#remove-all').disabled = busy > 0 || clients.length === 0;
  $('#remove-all').title = busy > 0 ? 'Stop all clients first' : '';
  drawShares();
  updateFlow();
}

// SDKPerf's label -> ours; the log shows the complete list
const HIGHLIGHTS = [
  ['Computed publish rate (msg/sec)', 'Average sent per second', c => c.sent],
  ['Computed subscriber rate (msg/sec across all subscribers)', 'Average received per second', c => c.received],
  ['Average latency for subs', 'Average latency'],
  ['99th percentile latency', '99th percentile latency'],
];

/** Consumers of one queue each get some of its messages, so what the others received looks missing to SDKPerf. */
function sharesQueue(client) {
  const s = effective(client);
  if (!usesQueue(s) || (createsQueue(s) && s.exclusiveQueue)) return false;
  return s.connections > 1 || shown().some(c => {
    const o = effective(c);
    return c.id !== client.id && usesQueue(o) && o.queue === s.queue;
  });
}

function drawChecks(c, st) {
  const found = st.checks;
  c.checks.hidden = !(c.received && found && st.received > 0);
  if (c.checks.hidden) return;
  const shared = sharesQueue(c.client);
  let verdict = 'Checks passed', state = 'RUNNING', text;
  if (!found.checked) {
    verdict = 'Not checked';
    state = '';
    text = 'Turn on order checking for the publisher too.';
  } else {
    if (found.outOfOrder || found.duplicates || (found.missing && !shared)) {
      verdict = 'Problems found';
      state = 'FAILED';
    }
    text = [found.outOfOrder ? count(found.outOfOrder) + ' out of order' : 'In order',
      shared ? null : (found.missing ? count(found.missing) : 'none') + ' missing',
      (found.duplicates ? count(found.duplicates) : 'none') + ' repeated'].filter(Boolean).join(', ')
      + (shared ? '. The other consumers of this queue get the rest.' : '');
  }
  if (c.checksText === verdict + text) return;
  c.checksText = verdict + text;
  c.checks.replaceChildren(h('span', { className: 'status ' + state, textContent: verdict }), h('span', { className: 'muted', textContent: text }));
}

function drawOutcome(c, st) {
  const found = active(c.client.id) ? [] : HIGHLIGHTS.flatMap(([label, name, applies]) => {
    const result = st.results.find(r => r.label === label);
    if (!result || (applies && !applies(c))) return [];
    if (!result.value.startsWith('N/A')) return [[name, result.value]];
    // SDKPerf measured messages, but this many took longer than its last bucket
    const { latencyGranularity, latencyBuckets } = effective(c.client);
    return st.latency ? [[name, 'Over ' + micros(2 ** latencyGranularity * latencyBuckets)]] : [];
  });
  c.outcome.hidden = found.length === 0;
  const text = JSON.stringify(found);
  if (c.outcomeText !== text) {
    c.outcomeText = text;
    c.outcome.replaceChildren(h('dl', {}, ...found.flatMap(([k, v]) => [h('dt', { textContent: k }), h('dd', { textContent: v })])));
  }
}

function drawSpark(c, live) {
  c.spark.style.visibility = c.rates.length > 1 && live ? 'visible' : 'hidden';
  if (!live) return;
  const max = Math.max(1, ...c.rates.flat());
  c.spark.replaceChildren(...['sent', 'received'].flatMap((key, i) => !c[key] ? [] : [svg('polyline', {
    class: 'series ' + key, 'vector-effect': 'non-scaling-stroke',
    points: c.rates.map((r, n) => `${100 - (c.rates.length - 1 - n) * 100 / 119},${34 - r[i] / max * 32}`).join(' '),
  })]));
}

function record() {
  const now = Date.now();
  const total = key => scenario.clients.reduce((sum, c) => sum + (statuses[c.id]?.[key] || 0), 0);
  history.push({ at: now, sent: total('sentRate'), received: total('receivedRate') });
  while (history[0].at < now - HISTORY_MS) history.shift();
  for (const [id, c] of cards) {
    if (!active(id)) { c.rates.length = 0; continue; }
    c.rates.push([statuses[id].sentRate, statuses[id].receivedRate]);
    if (c.rates.length > 120) c.rates.shift();
  }
}

// ---- chart ----

function niceMax(value) {
  const power = 10 ** Math.floor(Math.log10(Math.max(value, 10)));
  return [1, 2, 5, 10].map(m => m * power).find(m => m >= value);
}

/** Draws lines over the last two minutes. Series are [key in each point, name]; the key is also the CSS class. */
function lineChart(box, points, series) {
  box.redraw = () => lineChart(box, points, series);
  const width = box.clientWidth, height = box.clientHeight, left = 56, bottom = 22, top = 8;
  const plotW = width - left - 4, plotH = height - top - bottom;
  if (plotW <= 0 || !points.length) return;
  const end = points.at(-1).at;
  const max = niceMax(Math.max(0, ...points.flatMap(p => series.map(([key]) => p[key] ?? 0))));
  const x = at => left + plotW * (1 - (end - at) / HISTORY_MS);
  const y = v => top + plotH * (1 - v / max);
  const root = svg('svg', { viewBox: `0 0 ${width} ${height}`, 'aria-hidden': 'true' });
  const label = (text, tx, ty, anchor) => {
    const t = svg('text', { x: tx, y: ty, 'text-anchor': anchor });
    t.textContent = text;
    root.append(t);
  };
  for (const v of [0, max / 2, max]) {
    root.append(svg('line', { class: 'grid', x1: left, x2: left + plotW, y1: y(v), y2: y(v) }));
    label(count(v), left - 8, y(v) + 5, 'end');
  }
  label('2 min ago', left, height - 4, 'start');
  label('1 min ago', left + plotW / 2, height - 4, 'middle');
  label('Now', left + plotW, height - 4, 'end');
  for (const [key] of series) {
    // a queue has no depth while it does not exist, so leave a gap there
    let path = '', drawing = false;
    for (const p of points) {
      if (p[key] === undefined) { drawing = false; continue; }
      path += `${drawing ? 'L' : 'M'}${x(p.at)},${y(p[key])}`;
      drawing = true;
    }
    root.append(svg('path', { class: 'series ' + key, d: path }));
  }
  box.replaceChildren(root);

  if (box.pointer == null) return;
  const at = end - HISTORY_MS * (1 - box.pointer);
  const p = points.reduce((a, b) => Math.abs(b.at - at) < Math.abs(a.at - at) ? b : a);
  root.append(svg('line', { class: 'cross', x1: x(p.at), x2: x(p.at), y1: top, y2: top + plotH }));
  const tip = h('div', { className: 'tip' }, ...series.filter(([key]) => p[key] !== undefined).map(([key, name]) =>
    h('div', {}, h('i', { className: 'key ' + key }), h('b', { textContent: rate(p[key]) }), ' ' + name)),
    h('div', { className: 'muted', textContent: new Date(p.at).toLocaleTimeString() }));
  box.append(tip);
  tip.style.left = Math.max(0, x(p.at) + 12 + tip.offsetWidth > width ? x(p.at) - 12 - tip.offsetWidth : x(p.at) + 12) + 'px';
}

const drawChart = () => lineChart($('#chart'), history, [['sent', 'sent'], ['received', 'received']]);

for (const box of document.querySelectorAll('.chart')) {
  const point = at => { box.pointer = at; box.redraw?.(); };
  box.addEventListener('pointermove', e => {
    const r = box.getBoundingClientRect();
    point(Math.min(1, Math.max(0, (e.clientX - r.left - 56) / (r.width - 60))));
  });
  for (const type of ['pointerleave', 'blur']) box.addEventListener(type, () => point(null));
  box.addEventListener('keydown', e => {
    const step = { ArrowLeft: -1 / 60, ArrowRight: 1 / 60 }[e.key];
    if (!step) return;
    e.preventDefault();
    point(Math.min(1, Math.max(0, (box.pointer ?? 1) + step)));
  });
  addEventListener('resize', () => box.redraw?.());
}

// ---- queues ----

const depths = [];           // [{ at, q0: 12, q1: 0 }], numbered in the order the queues appear
let depthNames = [];
const MAX_DEPTHS = 4;        // as many as have a colour

const queueClients = () => shown().filter(c => usesQueue(effective(c)));

function showDepths({ queues, error }) {
  const names = [...new Set(queueClients().map(c => effective(c).queue))];
  if (JSON.stringify(names) !== JSON.stringify(depthNames)) { depthNames = names; depths.length = 0; }
  const configured = !!scenario.defaults.adminUrl;
  const panel = $('#depth');
  panel.hidden = names.length === 0;
  if (panel.hidden) return;
  const known = names.slice(0, MAX_DEPTHS);
  if (known.some(n => queues[n] !== undefined) || depths.length) {
    const now = { at: Date.now() };
    known.forEach((n, i) => { if (queues[n] !== undefined) now['q' + i] = queues[n]; });
    depths.push(now);
    while (depths[0].at < now.at - HISTORY_MS) depths.shift();
    if (depths.every(p => Object.keys(p).length === 1)) depths.length = 0;
  }
  const message = !configured ? 'To see how many messages wait in each queue, add the broker’s admin address to the shared settings.'
    : error ? 'Queue depths are not available. ' + error
    : !depths.length ? 'The graph starts when a client that uses a queue is running.'
    : names.length > MAX_DEPTHS ? `The first ${MAX_DEPTHS} of ${names.length} queues.`
    : 'Includes messages a client has but has not yet acknowledged, often up to a second’s worth.';
  $('p', panel).textContent = message;
  $('.chart', panel).hidden = !depths.length;
  $('.legend', panel).replaceChildren(...(depths.length ? known : []).map((n, i) => {
    const value = depths.at(-1)['q' + i];
    return h('li', {}, h('i', { className: 'key q' + i }), n + ' ', h('b', { textContent: value === undefined ? '' : count(value) }));
  }));
  if (depths.length) lineChart($('.chart', panel), depths, known.map((n, i) => ['q' + i, n]));
}

/** For every queue with several consumers, how its messages have been divided between them. */
function drawShares() {
  const groups = new Map();
  for (const c of queueClients()) {
    const { queue, browse } = effective(c);
    if (!browse) groups.set(queue, [...groups.get(queue) ?? [], c]);
  }
  const panels = [...groups].filter(([, clients]) => clients.length > 1).map(([queue, clients]) => {
    const total = clients.reduce((sum, c) => sum + (statuses[c.id]?.received ?? 0), 0);
    return total === 0 ? null : h('div', {},
      h('div', { className: 'chart-head' }, h('h2', { textContent: 'Share per Consumer' }), h('span', { className: 'muted', textContent: 'Messages received from ' + queue })),
      h('div', { className: 'bars' }, ...clients.flatMap(c => {
        const received = statuses[c.id]?.received ?? 0, share = received / total;
        const bar = svg('svg', { viewBox: '0 0 100 1', preserveAspectRatio: 'none', 'aria-hidden': 'true' },
          svg('rect', { class: 'track', width: 100, height: 1 }), svg('rect', { class: 'fill', width: share * 100, height: 1 }));
        return [h('span', { textContent: c.name }), bar, h('b', { textContent: Math.round(share * 100) + '%' }), h('span', { className: 'muted', textContent: count(received) })];
      })));
  }).filter(Boolean);
  $('#shares').hidden = panels.length === 0;
  $('#shares').replaceChildren(...panels);
}

// ---- latency ----

const micros = n => n >= 1000 ? (n / 1000).toLocaleString(undefined, { maximumFractionDigits: 1 }) + ' ms' : count(n) + ' µs';

/** How many messages took how long. The last bar holds everything slower, so it is set apart. */
function drawLatency(c, latency) {
  c.histogram.hidden = !latency;
  if (!latency) return;
  const text = JSON.stringify(latency);
  if (c.latencyText === text) return;
  c.latencyText = text;
  const { barMicros, counts } = latency, bars = counts.length - 1, most = Math.max(...counts);
  const slot = 100 / (bars + 2), slower = counts[bars];
  const plot = svg('svg', { viewBox: '0 0 100 80', preserveAspectRatio: 'none', role: 'img', 'aria-label': 'Latency histogram' },
    ...counts.map((n, i) => {
      const height = n === 0 ? 0 : Math.max(1, n / most * 78);
      const bar = svg('rect', { class: 'fill', x: (i < bars ? i : bars + 1) * slot, width: slot * .84, y: 80 - height, height });
      const title = svg('title', {});
      title.textContent = (i < bars ? `${micros(i * barMicros)} to ${micros((i + 1) * barMicros)}` : `Over ${micros(bars * barMicros)}`) + `: ${count(n)} messages`;
      // the whole column answers to the pointer, not just the bar
      return svg('g', {}, svg('rect', { class: 'hit', x: (i < bars ? i : bars + 1) * slot, width: slot, y: 0, height: 80 }), bar, title);
    }));
  c.histogram.replaceChildren(h('div', { className: 'muted', textContent: 'Messages by latency' }), plot,
    h('div', { className: 'muted scale' }, h('span', { textContent: '0' }), h('span', { textContent: micros(bars / 2 * barMicros) }),
      h('span', { textContent: `Over ${micros(bars * barMicros)}: ${count(slower)}` })));
}

// ---- settings form ----

/** Edits own in place. With inherited given, unchanged fields follow it and can be reset to it. */
function drawFields(own, inherited) {
  const current = { ...inherited, ...own };
  const redraw = key => {
    const scroll = $('#settings .fields').scrollTop;
    drawFields(own, inherited);
    $('#settings .fields').scrollTop = scroll;
    $('#f-' + key)?.focus();
  };
  // shared settings serve every kind of client, not just the one that would result from the shared role and protocol
  const kinds = inherited ? [current] : Object.keys(ROLES).flatMap(role =>
    Object.keys(PROTOCOLS).map(protocol => ({ ...current, role, protocol, shared: true })));
  $('#settings .fields').replaceChildren(...GROUPS.map(([title, fields, notes = []]) => {
    const rows = fields.filter(([, , , when]) => !when || kinds.some(when)).map(([key, label, type, , overruled]) => {
      const id = 'f-' + key;
      let input;
      if (type === PROTOCOLS) {
        input = h('div', { className: 'choices' }, ...Object.entries(type).map(([value, text]) => {
          const radio = h('input', { type: 'radio', name: key, value, checked: current[key] === value });
          if (radio.checked) radio.id = id;
          return h('label', {}, radio, h('span', { textContent: text }));
        }));
        input.setAttribute('role', 'radiogroup');
        input.setAttribute('aria-label', label);
      } else if (typeof type === 'object') {
        // number-like keys are sorted first by JavaScript, which suits these lists
        input = h('select', { id }, ...Object.entries(type).map(([value, text]) => h('option', { value, textContent: text })));
        input.value = String(current[key]);
      } else {
        input = h('input', { id, type, autocomplete: type === 'password' ? 'new-password' : 'off' });
        if (type === 'number') input.min = 0;
        if (type === 'checkbox') input.checked = !!current[key]; else input.value = current[key] ?? '';
      }
      const read = () => {
        if (type === PROTOCOLS) return $(':checked', input).value;
        if (type === 'checkbox') return input.checked;
        if (type === 'number') return input.value === '' ? undefined : Number(input.value);
        return typeof type === 'object' && type !== ROLES && /^\d+$/.test(input.value) ? Number(input.value) : input.value;
      };
      const store = () => {
        const value = read();
        if (value === undefined) delete own[key]; else own[key] = value;
      };
      if (overruled?.(current)) input.disabled = true;
      input.oninput = store;
      input.onchange = () => { store(); redraw(key); };
      const changed = inherited && own[key] !== undefined;
      return h('div', { className: 'field' }, h('label', { htmlFor: id, textContent: typeof label === 'function' ? label(current) : label }), input,
        changed ? h('div', { className: 'own' }, 'Set for this client', h('button', {
          type: 'button', className: 'link', textContent: 'Use Shared', onclick: () => { delete own[key]; redraw(key); },
        })) : null);
    });
    const advice = notes.filter(([, when]) => kinds.some(when)).map(([text]) => h('p', { className: 'muted', textContent: text }));
    return rows.length ? h('fieldset', {}, h('legend', { textContent: title }), ...rows, ...advice) : null;
  }).filter(Boolean));
}

function openSettings(title, hint, own, inherited, save, nameRow, button = 'Save Settings', id) {
  const dialog = $('#settings');
  $('h2', dialog).textContent = title;
  $('.hint', dialog).textContent = hint;
  $('.error', dialog).textContent = '';
  $('.dialog-foot button', dialog).textContent = button;
  $('.name', dialog)?.remove();
  if (nameRow) $('.fields', dialog).before(nameRow);
  $('.fields', dialog).onchange = null;
  drawFields(own, inherited);
  // shared settings on their own are not a command
  $('#preview').hidden = !inherited;
  $('.fields', dialog).oninput = inherited ? () => preview(id, own) : null;
  $('.fields', dialog).onclick = $('.fields', dialog).oninput;   // for Use Shared
  if (inherited) preview(id, own);
  $('form', dialog).onsubmit = async e => {
    e.preventDefault();
    try {
      await save();
      dialog.close();
      await refresh();
    } catch (error) {
      $('.error', dialog).textContent = error.message;
    }
  };
  dialog.showModal();
  $('.fields', dialog).scrollTop = 0;
}

function editShared() {
  const own = { ...scenario.defaults };
  openSettings('Shared Settings', 'Every client uses these unless it has its own. Running clients pick up changes when they next start.',
    own, null, () => api('PUT', 'defaults', own));
}

const nameField = input => h('div', { className: 'field name' }, h('label', { htmlFor: 'f-name', textContent: 'Client name' }), input);

function addClient(role) {
  // in a scenario, a new client joins in with what is there
  const own = open ? demoClient('', role, open.topic, { orderCheck: shown().some(c => effective(c).orderCheck) }).settings : { role };
  const name = () => CLIENT_NAMES[own.protocol ?? scenario.defaults.protocol] + (own.role === 'BOTH' ? 'Client' : ROLES[own.role]);
  const input = h('input', { id: 'f-name', value: name(), required: true, maxLength: 60 });
  let suggested = input.value;
  openSettings('Add ' + ROLES[role], 'Choose a protocol to see its options. Anything you leave alone follows the shared settings.',
    own, scenario.defaults, () => api('POST', 'clients', { name: input.value, settings: own }), nameField(input), 'Add ' + ROLES[role]);
  $('#settings .fields').onchange = () => {
    if (input.value === suggested) input.value = suggested = name();
  };
}

function editClient(id) {
  const client = scenario.clients.find(c => c.id === id);
  const own = { ...client.settings };
  const input = h('input', { id: 'f-name', value: client.name, required: true, maxLength: 60 });
  openSettings(client.name, 'Anything you change here applies to this client only. The rest follows the shared settings.',
    own, scenario.defaults, () => api('PUT', 'clients/' + id, { name: input.value, settings: own }),
    nameField(input), undefined, id);
}

// ---- command ----

/** Quotes what a Mac or Linux shell would otherwise interpret, such as the wildcards * and >. */
const quoted = argument => /^[\w@%+=:,./-]+$/.test(argument) ? argument : `'${argument.replaceAll("'", `'\\''`)}'`;
const commandText = c => c.problems.length ? c.problems.join(' ') : ['./' + c.script, ...c.arguments.map(quoted)].join(' ');

async function openCommand(id) {
  const client = scenario.clients.find(c => c.id === id), s = effective(client), dialog = $('#command');
  const command = await api('POST', 'command', { id, settings: client.settings });
  $('h2', dialog).textContent = 'Command for ' + client.name;
  $('pre', dialog).textContent = commandText(command);
  $('#copy-command').hidden = command.problems.length > 0;
  const secrets = command.arguments.some(a => a.endsWith('=********'));
  $('ul', dialog).replaceChildren(...[
    [secrets, 'Passwords and tokens are hidden. Put yours in place of the stars.'],
    [s.durationSeconds > 0, `The app stops this client after ${s.durationSeconds} seconds. From a terminal, stop it yourself.`],
    [createsQueue(s), 'The app keeps the queue while other clients need it. From a terminal, SDKPerf removes it as soon as this client stops, unless you add -nsr.'],
  ].filter(([applies]) => applies).map(([, text]) => h('li', { textContent: text })));
  $('tbody', dialog).replaceChildren(...command.arguments.map(a => {
    const name = a.split('=')[0];
    return h('tr', {}, h('td', {}, h('code', { textContent: a })), h('td', { textContent: OPTIONS[name] ?? '' }));
  }));
  dialog.showModal();
}

$('#copy-command').onclick = e => copy(e.currentTarget, $('#command pre').textContent);

/** Keeps the command in the settings form in step with what has been entered. */
let previewed = 0;
async function preview(id, own) {
  const turn = ++previewed;
  const command = await api('POST', 'command', { id, settings: own }).catch(() => null);
  if (command && turn === previewed) $('#preview pre').textContent = commandText(command);
}

// ---- log ----

let logTimer;

function openLog(id) {
  const dialog = $('#log'), pre = $('pre', dialog);
  let next = 0, resultText = null;
  $('h2', dialog).textContent = scenario.clients.find(c => c.id === id).name;
  $('#results').open = false;
  pre.textContent = '';
  const poll = async () => {
    try {
      const page = await api('GET', `clients/${id}/log?from=${next}`);
      // a restarted client starts a new log
      if (page.nextLine < next) { next = 0; pre.textContent = ''; return; }
      if (page.lines.length) {
        const following = pre.scrollHeight - pre.scrollTop - pre.clientHeight < 40;
        pre.append(page.lines.join('\n') + '\n');
        while (pre.childNodes.length > 400) pre.firstChild.remove();
        next = page.nextLine;
        if (following) pre.scrollTop = pre.scrollHeight;
      }
    } catch { /* the page-wide banner covers this */ }
    const results = statuses[id]?.results ?? [];
    if (resultText !== JSON.stringify(results)) {
      resultText = JSON.stringify(results);
      $('#results').hidden = results.length === 0;
      $('#results tbody').replaceChildren(...results.map(r => h('tr', {}, h('td', { textContent: r.label }), h('td', { textContent: r.value }))));
    }
  };
  dialog.showModal();
  poll();
  clearInterval(logTimer);
  logTimer = setInterval(poll, 500);
}

$('#log').addEventListener('close', () => clearInterval(logTimer));
async function copy(button, text) {
  const label = button.textContent;
  await navigator.clipboard.writeText(text);
  if (label === 'Copied') return;
  button.textContent = 'Copied';
  setTimeout(() => { button.textContent = label; }, 1500);
}
$('#copy-log').onclick = e => copy(e.currentTarget, $('#log pre').textContent);

// ---- buttons ----

for (const button of document.querySelectorAll('[data-close]')) button.onclick = () => button.closest('dialog').close();
$('#notice button').onclick = () => notify('');
$('#add-publisher').onclick = () => addClient('PUBLISHER');
$('#add-subscriber').onclick = () => addClient('SUBSCRIBER');
$('#keep').onclick = act(async () => {
  await api('POST', 'demo/keep');
  open = null;
  await refresh();
});
$('#edit-shared').onclick = editShared;
$('#start-all').onclick = act(async () => {
  const { problems } = await api('POST', 'start');
  if (problems.length) throw new Error(problems.join(' '));
});
$('#remove-all').onclick = act(async () => {
  if (!confirm(`Remove ${shown().length === 1 ? 'your client' : `all ${shown().length} of your clients`}? Save first if you want to keep them.`)) return;
  await api('DELETE', 'clients');
  await refresh();
});
$('#stop-all').onclick = act(() => api('POST', 'stop'));
$('#quit').onclick = act(async () => {
  if (confirm('Quit SDKPerf GUI? Running clients will be stopped, and changes you have not saved will be lost.')) await api('POST', 'quit');
});

$('#save').onclick = act(async () => {
  const saved = await api('GET', 'scenario');
  // your own clients, or the open scenario's as you have changed them
  saved.clients = saved.clients.filter(c => (c.demo ?? null) === (open?.id ?? null));
  for (const c of saved.clients) delete c.demo;
  // secrets do not belong in a file people share
  for (const s of [saved.defaults, ...saved.clients.map(c => c.settings)]) { delete s.password; delete s.restToken; delete s.adminPassword; }
  const link = h('a', { href: URL.createObjectURL(new Blob([JSON.stringify(saved, null, 2)], { type: 'application/json' })), download: 'sdkperf-scenario.json' });
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
});
$('#load').onclick = () => $('#file').click();
$('#file').onchange = act(async () => {
  const file = $('#file').files[0];
  $('#file').value = '';
  if (!file) return;
  let loaded;
  try {
    loaded = JSON.parse(await file.text());
  } catch {
    throw new Error(`${file.name} is not a scenario file.`);
  }
  const now = scenario.defaults;
  // keep the password you typed, but never send it to a different broker because a file says so
  if (now.password && loaded.defaults && loaded.defaults.host === now.host) loaded.defaults.password = now.password;
  if (now.adminPassword && loaded.defaults) loaded.defaults.adminPassword = now.adminPassword;   // the same goes for the admin address, which the backend checks
  await api('PUT', 'scenario', loaded);
  open = null;
  await refresh();
  if (now.password && !scenario.defaults.password) notify('Scenario loaded. Enter the password for its broker in the shared settings.');
});

const events = new EventSource('/api/events');
events.onopen = act(async () => { $('#offline').hidden = true; await refresh(); });
events.onerror = () => { $('#offline').hidden = false; };
events.addEventListener('depths', e => showDepths(JSON.parse(e.data)));
events.addEventListener('queues', e => {
  const queues = JSON.parse(e.data);
  $('#queues').hidden = queues.length === 0;
  $('#queues span').textContent = queues.length === 0 ? '' : (queues.length === 1 ? 'This queue' : 'These queues')
    + ' could not be removed and may still be on the broker: ' + queues.map(q => `${q.queue} (${q.host}, ${q.vpn})`).join('; ') + '.';
});
$('#retry-queues').onclick = act(async () => {
  if (scenario.clients.some(c => active(c.id))) throw new Error('Stop all clients first, because one of them may be using the queue.');
  await api('POST', 'queues/retry');
});
$('#ignore-queues').onclick = act(() => api('POST', 'queues/ignore'));
events.onmessage = e => {
  statuses = JSON.parse(e.data);
  record();
  update();
  const last = history.at(-1);
  $('#sent-rate').textContent = rate(last.sent);
  $('#received-rate').textContent = rate(last.received);
  drawChart();
};
