import { useEffect, useState } from 'react';
import { currentMember, memberErrorMessage, type Member } from './memberApi';

export function useMemberSession() {
  const [member, setMember] = useState<Member | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    currentMember(controller.signal)
      .then(setMember)
      .catch((failure) => {
        if (!controller.signal.aborted) setError(memberErrorMessage(failure));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [attempt]);

  function retry() {
    setLoading(true);
    setError('');
    setAttempt((previous) => previous + 1);
  }

  return { member, setMember, loading, error, retry };
}
