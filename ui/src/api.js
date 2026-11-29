// Thin HTTP client. No business rules here: the UI shows exactly what the API answers,
// including RFC 7807 problem details for errors.

export function newKey() {
  return crypto.randomUUID();
}

export async function call(method, path, { body, idempotencyKey } = {}) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (idempotencyKey) headers['Idempotency-Key'] = idempotencyKey;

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
