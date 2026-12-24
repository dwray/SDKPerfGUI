'use strict';

// Ready-made demos. Everything a demo depends on is set here, so shared settings other than the
// broker connection cannot break it. app.js loads after this file and supplies the functions that `tries` use.

const demoClient = (name, role, topic, settings) => ({
  name,
  settings: {
    role, topic, protocol: 'JCSMP', delivery: 'DIRECT', connections: 1, durationSeconds: 0,
    maxRate: false, messageRate: 100, messageSize: 100, messageCount: 100_000_000, requestReply: false,
    fromQueue: false, provisionQueue: true, exclusiveQueue: false, browse: false,
    subscriberDelayMs: 0, replyMode: false, latency: false, orderCheck: false,
    qos: 0, cleanSession: true, mqttRetain: false, willTopic: '', ...settings,
  },
});
// the publisher numbers its messages, and subscribers report any that are missing, repeated or out of order
const CHECKED = { orderCheck: true };
const pub = (name, topic, settings) => demoClient(name, 'PUBLISHER', topic, settings);
const sub = (name, topic, settings) => demoClient(name, 'SUBSCRIBER', topic, settings);
const queueSub = (name, topic, queue, settings) => sub(name, topic, { fromQueue: true, queue, ...CHECKED, ...settings });
const GUARANTEED = { delivery: 'PERSISTENT', ...CHECKED };

// tries: [button, what to look for, action, whether it can be used now (by default, while anything is running)]
const SCENARIOS = [
  {
    id: 'publish-subscribe', title: 'Publish and Subscribe', topic: 'demo/news/sport',
    text: 'Publishers send to topics without knowing who is listening. Each subscriber says which topics it wants, and a wildcard covers many at once.',
    clients: () => [
      pub('Sport Publisher', 'demo/news/sport'),
      pub('Weather Publisher', 'demo/news/weather', { messageRate: 50 }),
      sub('Sport Fan', 'demo/news/sport'),
      sub('News Desk', 'demo/news/>')],
    tries: [
      ['Add a Subscriber', 'The newcomer gets every message from now on, and nobody else notices.',
        () => addAndStart(sub('Weather Fan', 'demo/news/weather'))]],
  },
  {
    id: 'queues', title: 'Queues on Topics', topic: 'demo/orders/new',
    text: 'The publisher sends guaranteed messages to a topic. Each queue subscribes to it and gets its own copy, so the publisher needs to know nothing about queues. Each subscriber checks that nothing is missing, repeated or out of order.',
    clients: () => [
      pub('Orders', 'demo/orders/new', GUARANTEED),
      queueSub('Billing', 'demo/orders/new', 'demo-billing'),
      queueSub('Audit', 'demo/orders/>', 'demo-audit')],
    tries: [
      ['Add a Queue', 'The new queue gets its own copy too. Nothing changes for the publisher.',
        () => addAndStart(queueSub('Shipping', 'demo/orders/new', 'demo-shipping'))]],
  },
  {
    id: 'load-balancing', title: 'Load Balancing', topic: 'demo/jobs',
    text: 'Three workers share one queue. The broker gives each message to just one of them. A worker’s own share arrives in order, but the workers run side by side, so the queue as a whole is not processed in order.',
    clients: () => [
      pub('Jobs', 'demo/jobs', { ...GUARANTEED, messageRate: 300 }),
      ...[1, 2, 3].map(n => queueSub('Worker ' + n, 'demo/jobs', 'demo-workers'))],
    tries: [
      ['Stop a Worker', 'The others take over its share, and no message is lost.',
        () => stopClient(running('Worker')[0]), () => running('Worker').length > 1],
      ['Add a Worker', 'The load is spread more thinly straight away.',
        () => addAndStart(queueSub('Worker ' + (named('Worker').length + 1), 'demo/jobs', 'demo-workers'))]],
  },
  {
    id: 'failover', title: 'Failover', topic: 'demo/payments',
    text: 'The queue is exclusive: only one consumer receives, and the other stands by. This keeps messages in order, which each consumer checks as it goes.',
    clients: () => [
      pub('Payments', 'demo/payments', GUARANTEED),
      ...[1, 2].map(n => queueSub('Consumer ' + n, 'demo/payments', 'demo-payments', { exclusiveQueue: true }))],
    tries: [
      ['Stop the Active One', 'The standby starts receiving as soon as the active consumer has gone.',
        () => stopClient(busiest('Consumer')), () => running('Consumer').length > 1 && busiest('Consumer')],
      ['Start the Other', 'It becomes the new standby, and does not take over.',
        () => startClient(stopped('Consumer')[0]), () => running('Consumer').length === 1 && stopped('Consumer').length > 0]],
  },
  {
    id: 'guaranteed', title: 'Guaranteed Delivery', topic: 'demo/inbox',
    text: 'Messages wait in the queue while the subscriber is away. When it comes back, it catches up, and its checks show whether the backlog arrived complete and in order. The queue is removed once every client has stopped.',
    clients: () => [
      pub('Sender', 'demo/inbox', GUARANTEED),
      queueSub('Receiver', 'demo/inbox', 'demo-inbox')],
    tries: [
      ['Stop the Receiver', 'The sender carries on. Give it ten seconds or so to build up a backlog.',
        () => stopClient(running('Receiver')[0]), () => running('Receiver').length > 0 && running('Sender').length > 0],
      ['Start the Receiver', 'Its count jumps as it takes the backlog, then settles at the sender’s rate.',
        () => startClient(stopped('Receiver')[0]), () => stopped('Receiver').length > 0 && running('Sender').length > 0]],
  },
  {
    id: 'slow-consumer', title: 'Slow Consumer', topic: 'demo/prices',
    text: 'One subscriber takes a tenth of a second over each message and falls behind. The other is not held up. Both check for missing messages.',
    clients: () => [
      pub('Prices', 'demo/prices', { messageRate: 200, ...CHECKED }),
      sub('Fast Subscriber', 'demo/prices', CHECKED),
      sub('Slow Subscriber', 'demo/prices', { subscriberDelayMs: 100, ...CHECKED })],
    tries: [
      ['Speed It Up', 'It restarts with a delay of 2 milliseconds, and now keeps up.',
        () => restartWith(named('Slow')[0], { subscriberDelayMs: 2 }), () => running('Slow').length > 0],
      ['Overwhelm It', 'Prices now sends 20 MB per second. Direct messages are not kept for a subscriber that cannot keep up, so within half a minute or so the slow one reports some missing.',
        async () => {
          await restartWith(named('Slow')[0], { subscriberDelayMs: 1 });
          await restartWith(named('Prices')[0], { messageRate: 2000, messageSize: 10_000 });
        }, () => running('Slow').length > 0 && running('Prices').length > 0]],
  },
  {
    id: 'request-reply', title: 'Request and Reply', topic: 'demo/request',
    text: 'The requester says where to send the answer, and the replier returns each message to it. Both use ordinary topics.',
    clients: () => [
      pub('Requester', 'demo/request', { requestReply: true, messageRate: 50 }),
      sub('Replier', 'demo/request', { replyMode: true })],
    tries: [
      ['Stop the Replier', 'The requester goes on asking, but no more answers arrive.',
        () => stopClient(running('Replier')[0]), () => running('Replier').length > 0]],
  },
  {
    id: 'protocols', title: 'Mixed Protocols', topic: 'demo/devices/jcsmp',
    text: 'An MQTT client and a REST client publish, and a Solace client receives both. The broker translates. This needs its MQTT and REST ports as well.',
    clients: () => [
      pub('MQTT Sensor', 'demo/devices/mqtt', { protocol: 'MQTT', ...CHECKED }),
      pub('REST Service', 'demo/devices/rest', { protocol: 'REST', messageRate: 50, ...CHECKED }),
      sub('Solace Subscriber', 'demo/devices/>', CHECKED)],
    tries: [
      ['Add an MQTT Subscriber', 'It receives what the REST service sends, in its own protocol.',
        () => addAndStart(sub('MQTT Dashboard', 'demo/devices/#', { protocol: 'MQTT', ...CHECKED }))]],
  },
  {
    id: 'mqtt-will', title: 'MQTT Will', topic: 'demo/sensors/1/data',
    text: 'The sensor leaves a will message with the broker when it connects. If it vanishes without saying goodbye, the broker sends that message for it. This needs the broker’s MQTT port as well.',
    clients: () => [
      pub('Sensor', 'demo/sensors/1/data', { protocol: 'MQTT', messageRate: 10, qos: 1, willTopic: 'demo/sensors/1/status', willSize: 10, willQos: 1, willRetain: false }),
      sub('Dashboard', 'demo/sensors/+/data', { protocol: 'MQTT', qos: 1 }),
      sub('Alarm', 'demo/sensors/+/status', { protocol: 'MQTT', qos: 1 })],
    tries: [
      ['Cut Off the Sensor', 'Its connection drops without a goodbye, and the Alarm receives one message.',
        () => api('POST', `clients/${running('Sensor')[0].id}/kill`), () => running('Sensor').length > 0],
      ['Stop the Sensor', 'This time it disconnects properly, so there is no will message.',
        () => stopClient(running('Sensor')[0]), () => running('Sensor').length > 0],
      ['Start the Sensor', 'It connects again and leaves a new will.',
        () => startClient(stopped('Sensor')[0]), () => stopped('Sensor').length > 0 && running('Alarm').length > 0]],
  },
  {
    id: 'latency', title: 'Latency', topic: 'demo/latency',
    text: 'One client sends messages to itself through the broker and times each one. It stops after 20 seconds and shows the results on its card.',
    clients: () => [
      demoClient('Latency Test', 'BOTH', 'demo/latency', {
        latency: true, latencyStats: true, latencyWarmupSeconds: 2, latencyGranularity: 3, latencyBuckets: 32768,
        messageRate: 1000, durationSeconds: 20 })],
    tries: [
      ['Run at 4,000 per Second', 'Note the first run’s results, then compare the average and the 99th percentile.',
        () => restartWith(named('Latency')[0], { messageRate: 4000 }), () => named('Latency').length > 0]],
  },
];
