// Thin HTTP client. No business rules here: the UI shows exactly what the API answers,
// including RFC 7807 problem details for errors.

const API_KEY_STORAGE = 'ledger-explorer.apiKey';

// The API key is a per-browser convenience: kept in localStorage so a reload does not ask again.
export function loadApiKey() {
  try {
    return localStorage.getItem(API_KEY_STORAGE) || '';
  } catch {
    return '';
  }
}

export function saveApiKey(value) {
  try {
    localStorage.setItem(API_KEY_STORAGE, value);
  } catch {
    // Private mode or blocked storage: the key then lives only in memory for this page.
  }
}

let apiKey = loadApiKey();

export function setApiKey(value) {
  apiKey = value;
  saveApiKey(value);
}

export function newKey() {
  return crypto.randomUUID();
}

export async function call(method, path, { body, idempotencyKey } = {}) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;
  if (apiKey) headers['X-API-Key'] = apiKey;

  let response;
  try {
    response = await fetch(path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (error) {
    return { method, path, status: 0, ok: false, replayed: false, data: `Network error: ${error.message}` };
  }

  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = text;
  }
  return {
    method,
    path,
    status: response.status,
    ok: response.ok,
    replayed: response.headers.get('Idempotent-Replayed') === 'true',
    data,
  };
}
