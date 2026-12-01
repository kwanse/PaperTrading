import { useState, type FormEvent } from 'react';
import { Link, Navigate } from 'react-router-dom';
import {
  changeNickname, login, logout, MemberApiError, memberErrorMessage, register, withdrawMembership, type Member,
} from './memberApi';
import type { useMemberSession } from './useMemberSession';
import './member.css';

type Mode = 'login' | 'signup';

export function MemberPage({ session, mode }: { session: ReturnType<typeof useMemberSession>; mode: Mode }) {
  const [withdrawn, setWithdrawn] = useState(false);
  const [signupComplete, setSignupComplete] = useState(false);
  if (session.loading) return <section className="member-card" role="status">계정을 확인하고 있습니다.</section>;
  if (session.error) return <section className="member-card">
    <p role="alert">{session.error}</p>
    <button className="primary-button" onClick={session.retry}>다시 시도</button>
  </section>;
  if (session.member && mode === 'signup') {
    if (!signupComplete) return <Navigate to="/member" replace />;
    return <section className="member-card">
      <h1>회원가입 완료</h1>
      <MemberIdentity member={session.member} />
      <Link className="primary-button" to="/member" replace>내 계정으로</Link>
    </section>;
  }

  return <section className="member-card">
    {withdrawn && !session.member && mode === 'login' && <p role="status">회원탈퇴가 완료되었습니다.</p>}
    {session.member
      ? <ProfileForm member={session.member} onChange={session.setMember} onWithdrawal={() => {
        session.setMember(null);
        setWithdrawn(true);
      }} />
      : <CredentialsForm key={mode} mode={mode} onSuccess={(member) => {
        setWithdrawn(false);
        setSignupComplete(mode === 'signup');
        session.setMember(member);
      }} />}
  </section>;
}

function MemberIdentity({ member }: { member: Member }) {
  return <dl className="member-identity">
    <div><dt>내 닉네임</dt><dd>{member.nickname}</dd></div>
    <div><dt>로그인 아이디</dt><dd>{member.loginId}</dd></div>
  </dl>;
}

function CredentialsForm({ mode, onSuccess }: { mode: Mode; onSuccess: (member: Member) => void }) {
  const signup = mode === 'signup';
  const title = signup ? '회원가입' : '로그인';
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending) return;
    const fields = new FormData(event.currentTarget);
    const loginId = String(fields.get('loginId'));
    const password = String(fields.get('password'));
    setPending(true);
    setError('');
    try {
      const member = signup ? await register(loginId, password) : await login(loginId, password);
      onSuccess(member);
    } catch (failure) {
      setError(memberErrorMessage(failure));
    } finally {
      setPending(false);
    }
  }

  return <>
    <h1>{title}</h1>
    <form className="member-form" onSubmit={submit}>
      <label>아이디
        <input name="loginId" autoComplete="username" autoCapitalize="none" spellCheck={false}
          required maxLength={20} pattern="[A-Za-z0-9_]+" aria-describedby={signup ? 'login-id-help' : undefined} />
      </label>
      {signup && <small id="login-id-help">영문, 숫자, 밑줄로 최대 20자. 대소문자는 구분하지 않습니다.</small>}
      <label>비밀번호
        <input name="password" type="password" required minLength={signup ? 8 : undefined} maxLength={128}
          autoComplete={signup ? 'new-password' : 'current-password'}
          aria-describedby={signup ? 'pw-help' : undefined} />
      </label>
      {signup && <small id="pw-help">8~128자로 입력해 주세요.</small>}
      {signup && <p>닉네임은 가입하면 자동으로 정해집니다. 나중에 내 계정에서 변경할 수 있습니다.</p>}
      {error && <p role="alert">{error}</p>}
      <button className="primary-button" disabled={pending}>{title}</button>
    </form>
    <Link className="member-secondary" to={signup ? '/member' : '/member/signup'}>
      {signup ? '로그인으로 돌아가기' : '회원가입'}
    </Link>
  </>;
}

function ProfileForm({ member, onChange, onWithdrawal }: {
  member: Member;
  onChange: (member: Member | null) => void;
  onWithdrawal: () => void;
}) {
  const [nickname, setNickname] = useState(member.nickname);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [confirmingWithdrawal, setConfirmingWithdrawal] = useState(false);

  async function update(action: () => Promise<void>) {
    if (pending) return;
    setPending(true);
    setError('');
    setNotice('');
    try {
      await action();
    } catch (failure) {
      if (failure instanceof MemberApiError && failure.status === 401) onChange(null);
      else setError(memberErrorMessage(failure));
    } finally {
      setPending(false);
    }
  }

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void update(async () => {
      const updated = await changeNickname(nickname);
      onChange(updated);
      setNickname(updated.nickname);
      setNotice('닉네임을 저장했습니다.');
    });
  }

  function signOut() {
    void update(async () => {
      await logout();
      onChange(null);
    });
  }

  function showWithdrawalForm(show: boolean) {
    setConfirmingWithdrawal(show);
    setError('');
    setNotice('');
  }

  function withdraw(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const password = String(new FormData(event.currentTarget).get('password'));
    void update(async () => {
      await withdrawMembership(password);
      onWithdrawal();
    });
  }

  if (confirmingWithdrawal) return <>
    <h1>회원탈퇴</h1>
    <p><strong>{member.loginId}</strong> 계정을 삭제하면 복구할 수 없습니다.</p>
    <form className="member-form" onSubmit={withdraw}>
      <label>현재 비밀번호
        <input name="password" type="password" autoComplete="current-password" required maxLength={128} autoFocus />
      </label>
      {error && <p role="alert">{error}</p>}
      <button className="withdraw-button" type="submit" disabled={pending}>계정 영구 삭제</button>
      <button className="member-secondary" type="button" disabled={pending}
        onClick={() => showWithdrawalForm(false)}>취소</button>
    </form>
  </>;

  return <>
    <h1>내 계정</h1>
    <MemberIdentity member={member} />
    <details className="nickname-editor">
      <summary>닉네임 변경</summary>
      <form className="member-form" onSubmit={save}>
        <label>새 닉네임
          <input name="nickname" autoComplete="nickname" maxLength={20} required value={nickname}
            onChange={(event) => { setNickname(event.target.value); setNotice(''); }} />
        </label>
        <small>다른 회원과 같은 닉네임을 사용할 수 있습니다.</small>
        <button className="primary-button" disabled={pending || !nickname.trim() || nickname.trim() === member.nickname}>
          닉네임 저장
        </button>
      </form>
    </details>
    {error && <p role="alert">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    <button className="member-secondary" disabled={pending} onClick={signOut}>로그아웃</button>
    <button className="member-secondary" disabled={pending} onClick={() => showWithdrawalForm(true)}>회원탈퇴</button>
  </>;
}
