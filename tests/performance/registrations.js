import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

// The runner supplies ephemeral bearer tokens through stdin before this script.
const { origin, section, tokens, mode, runId } = fixture;
const lastSeat = mode === 'last-seat';
const clients = lastSeat ? 100 : 50;
const accepted = new Counter('accepted_registrations');
const rejected = new Counter('business_rejections');
const unexpected = new Counter('unexpected_failures');
const roundTrip = new Trend('registration_round_trip', true);
const startOffset = new Trend('registration_start_offset');
const endOffset = new Trend('registration_end_offset');

export const options = {
  summaryTrendStats: ['min', 'max', 'p(50)', 'p(95)', 'p(99)'],
  scenarios: {
    registration: { executor: 'per-vu-iterations', vus: clients, iterations: 1, maxDuration: '30s' },
  },
  summaryTrendStats: ['min', 'max', 'p(50)', 'p(95)', 'p(99)', 'count'],
  thresholds: {
    iterations: [`count==${clients}`],
    http_reqs: [`count==${clients}`],
    accepted_registrations: [`count==${lastSeat ? 1 : 50}`],
    business_rejections: [`count==${lastSeat ? 99 : 0}`],
    unexpected_failures: ['count==0'],
    ...(lastSeat ? {} : { registration_round_trip: ['p(95)<2000'] }),
  },
};

export function setup() {
  if (!['last-seat', 'healthy'].includes(mode) || tokens.length !== clients || new Set(tokens).size !== clients) {
    throw new Error('The scenario requires one token per distinct test principal');
  }
  return Date.now() + 500;
}

export default function (releaseAt) {
  const vu = exec.vu.idInTest;
  const headers = {
    Authorization: `Bearer ${tokens[vu - 1]}`,
    'Content-Type': 'application/json',
    'Idempotency-Key': `${runId}-${vu}`,
  };
  const body = JSON.stringify({ sectionId: section });
  sleep(Math.max(0, releaseAt - Date.now()) / 1000);
  const started = Date.now();
  const response = http.post(`${origin}/api/v1/registrations`, body, { headers, redirects: 0, timeout: '10s' });
  const finished = Date.now();
  roundTrip.add(finished - started);
  startOffset.add(started - releaseAt);
  endOffset.add(finished - releaseAt);

  let code;
  try {
    code = response.json('code');
  } catch (_) {
    code = undefined;
  }
  const success = response.status === 201;
  const seatFull = lastSeat && response.status === 409 && code === 'SECTION_FULL';
  const failure = !success && !seatFull;
  accepted.add(Number(success));
  rejected.add(Number(seatFull));
  unexpected.add(Number(failure));
  if (failure) {
    const safeCode = typeof code === 'string' && /^[A-Z_]{1,64}$/.test(code) ? code : 'UNKNOWN';
    console.error(`vu=${vu} status=${response.status} code=${safeCode} transport=${response.error_code || 0}`);
  }
}

export function handleSummary(data) {
  const metrics = Object.fromEntries(Object.entries(data.metrics).map(([name, metric]) => [name, metric.values]));
  return { stdout: `SDU_K6_RESULT ${JSON.stringify({ mode, clients, metrics })}\n` };
}
