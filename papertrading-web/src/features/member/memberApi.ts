export interface Member {
  loginId: string;
  nickname: string;
}

export class MemberApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

const membersPath = '/api/members';
const sessionPath = `${membersPath}/session`;

async function request(path: string, options: RequestInit = {}): Promise<Response> {
  const response = await fetch(path, { credentials: 'same-origin', ...options });
  if (!response.ok) {
    const error = await response.json().catch(() => null);
    throw new MemberApiError(response.status, error?.message || '요청을 처리할 수 없습니다. 다시 시도해 주세요.');
  }
  return response;
}

async function sendMember(path: string, method: string, fields: Record<string, string>): Promise<Member> {
  const response = await request(path, {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(fields),
  });
  return response.json();
}

export async function currentMember(signal: AbortSignal): Promise<Member | null> {
  const response = await request(sessionPath, { signal, cache: 'no-store' });
  return response.status === 204 ? null : response.json();
}

export function login(loginId: string, password: string) {
  return sendMember(sessionPath, 'POST', { loginId, password });
}

export function register(loginId: string, password: string, nickname: string) {
  const fields: Record<string, string> = { loginId, password };
  if (nickname.trim()) fields.nickname = nickname;
  return sendMember(membersPath, 'POST', fields);
}

export function changeNickname(nickname: string) {
  return sendMember(`${membersPath}/me/nickname`, 'PATCH', { nickname });
}

export async function logout() {
  await request(sessionPath, { method: 'DELETE' });
}

export async function withdrawMembership(password: string) {
  await request(`${membersPath}/me`, {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ password }),
  });
}

export function memberErrorMessage(error: unknown) {
  return error instanceof MemberApiError ? error.message : '서버에 연결할 수 없습니다. 다시 시도해 주세요.';
}
