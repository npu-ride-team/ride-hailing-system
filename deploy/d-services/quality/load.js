// Only the Python runner creates this disposable session and its billable orders.
import http from 'k6/http';
import exec from 'k6/execution';
import { check } from 'k6';
import { Trend } from 'k6/metrics';

const session = JSON.parse(__ENV.D_PERF_SESSION);
if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(session.url)) throw Error('Use the loopback fixture');
const quoteMs = new Trend('quote_ms', true);
const payMs = new Trend('payment_ms', true);
const holdMs = new Trend('withdrawal_ms', true);

export const options = {
  scenarios: {
    rides: {
      executor: 'shared-iterations',
      vus: session.vus,
      iterations: session.orders.length,
      maxDuration: '3m',
    },
  },
  maxRedirects: 0,
  thresholds: {
    http_req_failed: ['rate==0'],
    checks: ['rate==1'],
    iterations: ['count==' + session.orders.length],
    http_reqs: ['count==' + session.orders.length * 3],
  },
};

function post(path, body, role, trend, label, verify) {
  const response = http.post(session.url + path, JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + session[role] },
    tags: { name: label },
    timeout: '12s',
  });
  trend.add(response.timings.duration);
  if (response.status !== 200) console.error(label + ' HTTP ' + response.status);
  return check(response, { [label]: (r) => r.status === 200 && verify(r.json()) });
}

export default function () {
  const order = session.orders[exec.scenario.iterationInTest];
  const finance = '/payment/api/finance';
  if (
    !post(
      '/pricing/api/pricing/quotes',
      {
        cityCode: 'XIAN',
        vehicleType: 'STANDARD',
        routeId: 'demo-route',
      },
      'passenger',
      quoteMs,
      'quote',
      (q) => q.amountFen === 1500 && !!q.id,
    )
  )
    return;
  if (
    !post(
      finance + '/orders/' + order + '/payments',
      {
        requestKey: 'load-pay-' + order,
        channel: 'ALIPAY',
        outcome: 'SUCCESS',
      },
      'passenger',
      payMs,
      'payment',
      (p) => p.status === 'SUCCESS' && p.amountFen === 2000,
    )
  )
    return;
  post(
    finance + '/withdrawals',
    {
      requestKey: 'load-hold-' + order,
      amountFen: 500,
      accountLabel: 'demo',
      password: session.password,
    },
    'driver',
    holdMs,
    'withdrawal',
    (w) => w.status === 'PENDING' && w.amountFen === 500,
  );
}
