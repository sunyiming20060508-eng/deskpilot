import { useState, type FormEvent } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { activateInvitation } from '../api/endpoints';
import { getDefaultRouteForRole, useAuthStore } from '../store/authStore';

export function ActivatePage() {
  const token = useLocation().hash.slice(1);
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function activate(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const password = String(form.get('password'));
    if (password !== form.get('confirm')) {
      setError('两次输入的密码不一致');
      return;
    }
    setBusy(true);
    setError('');
    try {
      const { accessToken, user } = await activateInvitation(token, password);
      queryClient.clear();
      useAuthStore.getState().setSession(accessToken, user);
      navigate(getDefaultRouteForRole(user.role), { replace: true });
    } catch (err) {
      setError(err instanceof Error ? err.message : '激活失败，请稍后重试');
      setBusy(false);
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-slate-50 px-5">
      <section className="w-full max-w-md rounded-2xl border bg-white p-8 shadow-sm">
        <p className="text-sm font-semibold text-indigo-700">DeskPilot</p>
        <h1 className="mt-3 text-2xl font-semibold text-slate-900">激活员工账号</h1>
        {/^[0-9a-f]{64}$/.test(token) ? (
          <form onSubmit={activate} className="mt-5 space-y-4 text-sm">
            <p className="text-slate-600">设置登录密码后进入工作台，邀请链接随即失效。</p>
            {['password', 'confirm'].map((name) => (
              <label key={name} className="block font-medium">
                {name === 'password' ? '设置密码' : '确认密码'}
                <input type="password" name={name} required minLength={8} autoComplete="new-password"
                  placeholder="至少 8 位" className="mt-1 block w-full rounded-lg border px-3 py-2.5" />
              </label>
            ))}
            {error && <p role="alert" className="text-red-700">{error}</p>}
            <button disabled={busy} className="w-full rounded-lg bg-slate-900 py-3 font-medium text-white disabled:opacity-50">
              {busy ? '正在激活…' : '激活并进入工作台'}
            </button>
          </form>
        ) : <p role="alert" className="mt-4 text-sm text-red-700">邀请链接不完整，请联系管理员重新生成。</p>}
        <Link to="/login" className="mt-5 inline-block text-sm text-indigo-700">返回登录</Link>
      </section>
    </main>
  );
}
