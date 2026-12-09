import { useState } from 'react';
import { call, loadApiKey, newKey, setApiKey } from './api.js';

// Ledger Explorer: a demo client for the API. It only collects input, calls endpoints and
// displays responses. All rules (balances, idempotency, locking) live in the backend.

export default function App() {
  const [log, setLog] = useState([]);

  async function run(method, path, options) {
    const result = await call(method, path, options);
    setLog((entries) => [{ ...result, at: new Date().toLocaleTimeString() }, ...entries].slice(0, 20));
    return result;
  }

  return (
    <main>
      <header>
        <h1>Ledger Explorer</h1>
        <p>
          Demo client for the payment ledger API. Amounts are in minor units (10000 = 100.00).
          API docs: <a href="/swagger-ui.html">Swagger UI</a>
        </p>
        <ApiKeyField />
      </header>
      <div className="grid">
        <CreateAccount run={run} />
        <LookupAccount run={run} />
        <Transfer run={run} />
        <Reconcile run={run} />
      </div>
      <ActivityLog entries={log} />
    </main>
  );
}

// Every API call needs an X-API-Key (ADR 0020). The UI only forwards it; the backend decides
// what this key may do.
function ApiKeyField() {
  const [value, setValue] = useState(loadApiKey());
  return (
    <label className="api-key">
      API key{' '}
      <input
        type="password"
        placeholder="lk_..."
        value={value}
        onChange={(e) => {
          setValue(e.target.value);
          setApiKey(e.target.value.trim());
        }}
        autoComplete="off"
      />
    </label>
  );
}

function Panel({ title, children }) {
  return (
    <section className="panel">
      <h2>{title}</h2>
      {children}
    </section>
  );
}

function Result({ result }) {
  if (!result) return null;
  return (
    <div className={`result ${result.ok ? 'ok' : 'error'}`}>
      <div className="status">
        HTTP {result.status}
        {result.replayed && <span className="badge">Replayed</span>}
      </div>
      <pre>{typeof result.data === 'string' ? result.data : JSON.stringify(result.data, null, 2)}</pre>
    </div>
  );
}

function CreateAccount({ run }) {
  const [form, setForm] = useState({ name: '', type: 'CUSTOMER', currency: 'IDR' });
  const [result, setResult] = useState(null);
  const set = (field) => (e) => setForm({ ...form, [field]: e.target.value });

  async function submit(e) {
    e.preventDefault();
    setResult(await run('POST', '/accounts', { body: form, idempotencyKey: newKey() }));
  }

  return (
    <Panel title="Create account">
      <form onSubmit={submit}>
        <label>Name <input value={form.name} onChange={set('name')} required /></label>
        <label>
          Type
          <select value={form.type} onChange={set('type')}>
            <option value="CUSTOMER">CUSTOMER</option>
            <option value="SYSTEM">SYSTEM (may go negative, e.g. funding)</option>
          </select>
        </label>
        <label>Currency <input value={form.currency} onChange={set('currency')} maxLength={3} required /></label>
        <button type="submit">Create</button>
      </form>
      <Result result={result} />
    </Panel>
  );
}

function LookupAccount({ run }) {
  const [id, setId] = useState('');
  const [account, setAccount] = useState(null);
  const [balance, setBalance] = useState(null);

  async function submit(e) {
    e.preventDefault();
    setAccount(await run('GET', `/accounts/${id}`));
    setBalance(await run('GET', `/accounts/${id}/balance`));
  }

  return (
    <Panel title="Account and balance">
      <form onSubmit={submit}>
        <label>Account id <input type="number" min="1" value={id} onChange={(e) => setId(e.target.value)} required /></label>
        <button type="submit">Look up</button>
      </form>
      <Result result={account} />
      <Result result={balance} />
    </Panel>
  );
}

function Transfer({ run }) {
  const [form, setForm] = useState({ fromAccountId: '', toAccountId: '', amount: '', description: '' });
  const [key, setKey] = useState(newKey());
  const [result, setResult] = useState(null);
  const set = (field) => (e) => setForm({ ...form, [field]: e.target.value });

  async function submit(e) {
    e.preventDefault();
    const body = {
      fromAccountId: Number(form.fromAccountId),
      toAccountId: Number(form.toAccountId),
      amount: Number(form.amount),
      description: form.description || undefined,
    };
    setResult(await run('POST', '/transfers', { body, idempotencyKey: key }));
  }

  return (
    <Panel title="Transfer">
      <form onSubmit={submit}>
        <label>From account <input type="number" value={form.fromAccountId} onChange={set('fromAccountId')} required /></label>
        <label>To account <input type="number" value={form.toAccountId} onChange={set('toAccountId')} required /></label>
        <label>Amount (minor units) <input type="number" min="1" value={form.amount} onChange={set('amount')} required /></label>
        <label>Description <input value={form.description} onChange={set('description')} /></label>
        <div className="key">
          Idempotency-Key <code>{key}</code>
          <button type="button" className="secondary" onClick={() => setKey(newKey())}>New key</button>
        </div>
        <button type="submit">Send transfer</button>
        <p className="hint">
          Send twice with the same key: the second answer is a replay and no money moves.
          Change the amount and send again with the same key: 409 Conflict.
        </p>
      </form>
      <Result result={result} />
    </Panel>
  );
}

function Reconcile({ run }) {
  const [result, setResult] = useState(null);

  return (
    <Panel title="Reconciliation">
      <p className="hint">Compares every cached balance with the sum of its ledger lines.</p>
      <button onClick={async () => setResult(await run('POST', '/reconciliations', { idempotencyKey: newKey() }))}>
        Run reconciliation
      </button>
      <Result result={result} />
    </Panel>
  );
}

function ActivityLog({ entries }) {
  return (
    <section className="panel log">
      <h2>Activity</h2>
      {entries.length === 0 && <p className="hint">Requests you send appear here.</p>}
      <ul>
        {entries.map((entry, i) => (
          <li key={i} className={entry.ok ? 'ok' : 'error'}>
            <span className="time">{entry.at}</span> {entry.method} {entry.path} → {entry.status}
            {entry.replayed && <span className="badge">Replayed</span>}
          </li>
        ))}
      </ul>
    </section>
  );
}
