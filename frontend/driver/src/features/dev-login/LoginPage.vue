<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import { useRouter, useRoute } from 'vue-router';
import { RhButton, RhIcon, toast } from '@rh/ui-mobile';
import { ApiError, http, humanize } from '@rh/api';
import { useSession } from '../../stores/session';

const router = useRouter();
const route = useRoute();
const session = useSession();
const registering = ref(false);
const username = ref('');
const nickname = ref('');
const password = ref('');
const confirmPassword = ref('');
const busy = ref(false);
const visible = ref(false);
const submitted = ref(false);
const formError = ref(session.message);
const nameInput = ref<HTMLInputElement>();
const namePattern = /^[a-zA-Z0-9_]{3,40}$/;
const nameHint = '3–40 位英文字母、数字或下划线';
const passwordHint = '8–72 个字符，最多 72 个 UTF-8 字节，不能全为空格';
const availability = ref<'idle' | 'checking' | 'taken' | 'free' | 'unknown'>('idle');
const availabilityText = {
  idle: nameHint,
  checking: '正在检查用户名…',
  taken: '用户名已存在，请换一个或直接登录',
  free: '用户名可用',
  unknown: '暂时无法检查，将在注册时确认',
};

// 输入或切换模式时取消上一轮预检，迟到的结果不能覆盖注册接口返回的冲突。
watch([username, registering], ([value, register], _, onCleanup) => {
  availability.value = 'idle';
  if (!register || !namePattern.test(value.trim())) return;
  const controller = new AbortController();
  const timer = window.setTimeout(async () => {
    if (busy.value || availability.value === 'taken') return;
    availability.value = 'checking';
    try {
      const { data } = await http.get<{ available: boolean }>('/api/auth/username-available', {
        params: { username: value.trim() },
        signal: controller.signal,
      });
      if (!controller.signal.aborted && availability.value === 'checking') {
        availability.value = data.available ? 'free' : 'taken';
      }
    } catch {
      if (!controller.signal.aborted && availability.value === 'checking') availability.value = 'unknown';
    }
  }, 350);
  onCleanup(() => {
    clearTimeout(timer);
    controller.abort();
  });
});

const nameError = computed(() => {
  if (!username.value.trim()) return submitted.value ? '请输入用户名' : '';
  if (!registering.value) return '';
  if (!namePattern.test(username.value.trim())) return '用户名需为 ' + nameHint;
  return availability.value === 'taken' ? availabilityText.taken : '';
});
const nicknameIssue = ref('');
watch(nickname, () => {
  nicknameIssue.value = '';
});
const nicknameError = computed(() => {
  if (!registering.value || !nickname.value) return '';
  if (!nickname.value.trim() || Array.from(nickname.value.trim()).length > 12 || /[\p{Cc}]/u.test(nickname.value)) {
    return '昵称需为 1–12 个字符，不能全为空格或含控制字符';
  }
  return nicknameIssue.value;
});
const passwordError = computed(() => {
  if (!password.value) return submitted.value ? '请输入密码' : '';
  if (!registering.value) return '';
  if (!password.value.trim()) return '密码不能全为空格';
  if (Array.from(password.value).length < 8) return '密码至少要有 8 个字符';
  if (new TextEncoder().encode(password.value).length > 72) return '密码超过 72 个 UTF-8 字节，请缩短';
  return '';
});
const confirmError = computed(() => {
  if (!registering.value) return '';
  if (!confirmPassword.value) return submitted.value ? '请再次输入密码' : '';
  return password.value === confirmPassword.value ? '' : '两次输入的密码不一致';
});

function switchMode() {
  if (busy.value) return;
  registering.value = !registering.value;
  submitted.value = visible.value = false;
  nickname.value = password.value = confirmPassword.value = formError.value = '';
  nextTick(() => nameInput.value?.focus());
}

async function authenticate(event: SubmitEvent) {
  if (busy.value) return;
  submitted.value = true;
  formError.value = '';
  if (nameError.value || nicknameError.value || passwordError.value || confirmError.value) {
    const form = event.currentTarget as HTMLFormElement;
    await nextTick();
    form.querySelector<HTMLInputElement>('[aria-invalid="true"]')?.focus();
    return;
  }
  if (availability.value === 'checking') availability.value = 'idle';
  busy.value = true;
  const credentials = { username: username.value.trim(), password: password.value };
  let created = false;
  try {
    if (registering.value) {
      await http.post('/api/auth/register', {
        ...credentials,
        nickname: nickname.value.trim() || undefined,
        confirmPassword: confirmPassword.value,
        role: 'DRIVER',
      });
      created = true;
    }
    const { data } = await http.post<{
      token: string;
      user: { id: number; role: string; approved: boolean };
    }>('/api/auth/login', credentials);
    if (!data?.token?.trim() || !data.user?.id) {
      throw new Error('登录信息不完整，请重试');
    }
    if (data.user.role !== 'DRIVER') {
      formError.value = '请使用司机账号登录';
      await http.post('/api/auth/logout', null, { headers: { Authorization: 'Bearer ' + data.token } });
      return;
    }
    session.signIn(String(data.user.id), data.token);
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/workbench';
    if (data.user.approved) toast('登录成功', 'success');
    else toast('请联系管理员审核并绑定测试车辆，再设置运营城市出车', 'info', 5000);
    void router.replace(redirect);
  } catch (error) {
    if (created) {
      registering.value = submitted.value = visible.value = false;
      password.value = confirmPassword.value = '';
      formError.value = '注册成功，自动登录失败。请重新登录。' + humanize(error);
    } else if (registering.value && error instanceof ApiError && error.isConflict) {
      availability.value = 'taken';
      nextTick(() => nameInput.value?.focus());
    } else if (registering.value && error instanceof ApiError && error.details?.[0]?.field === 'nickname') {
      nicknameIssue.value = error.details[0].message;
    } else {
      formError.value = humanize(error);
    }
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="login">
    <section>
      <header><span class="xj-brand">行间</span><span class="terminal">司机端</span></header>
      <div class="scene" :class="{ compact: registering }" />
      <form novalidate @submit.prevent="authenticate" @input="formError = ''">
        <div class="row">
          <h1>{{ registering ? '注册司机账号' : '司机登录' }}</h1>
          <button type="button" class="register" :disabled="busy" @click="switchMode">
            {{ registering ? '返回登录' : '注册司机账号' }}
          </button>
        </div>
        <div class="field">
          <label for="username">用户名</label>
          <input
            id="username"
            ref="nameInput"
            v-model="username"
            autocomplete="username"
            autocapitalize="none"
            spellcheck="false"
            required
            :disabled="busy"
            placeholder="请输入司机账号"
            :aria-invalid="!!nameError"
            aria-describedby="nameHint"
          />
          <small
            id="nameHint"
            aria-live="polite"
            :class="{ error: nameError, ok: availability === 'free' }"
            v-show="registering || nameError"
            >{{ nameError || availabilityText[availability] }}</small
          >
        </div>
        <div v-if="registering" class="field">
          <label for="nickname">昵称 <span>（选填）</span></label>
          <input
            id="nickname"
            v-model="nickname"
            autocomplete="nickname"
            :disabled="busy"
            placeholder="1–12 个字符"
            :aria-invalid="!!nicknameError"
            aria-describedby="nicknameHint"
          />
          <small v-if="nicknameError" id="nicknameHint" class="error" role="alert">{{ nicknameError }}</small>
        </div>
        <div class="field">
          <label for="password">密码</label>
          <div class="secret">
            <input
              id="password"
              v-model="password"
              :type="visible ? 'text' : 'password'"
              :autocomplete="registering ? 'new-password' : 'current-password'"
              required
              :disabled="busy"
              :aria-invalid="!!passwordError"
              aria-describedby="passwordHint"
              placeholder="请输入密码"
            />
            <button
              type="button"
              class="eye"
              :aria-label="visible ? '隐藏密码' : '显示密码'"
              @click="visible = !visible"
            >
              <RhIcon :name="visible ? 'hidden' : 'eye'" />
            </button>
          </div>
          <small
            id="passwordHint"
            aria-live="polite"
            :class="{ error: passwordError }"
            v-show="registering || passwordError"
            >{{ passwordError || passwordHint }}</small
          >
        </div>
        <div v-if="registering" class="field">
          <label for="confirmPassword">确认密码</label>
          <input
            id="confirmPassword"
            v-model="confirmPassword"
            :type="visible ? 'text' : 'password'"
            autocomplete="new-password"
            required
            :disabled="busy"
            placeholder="请再次输入密码"
            :aria-invalid="!!confirmError"
            aria-describedby="confirmHint"
          />
          <small v-if="confirmError" id="confirmHint" class="error" role="alert">{{ confirmError }}</small>
        </div>
        <small v-if="formError" role="alert" class="error">{{ formError }}</small>
        <RhButton :loading="busy"
          >{{ registering ? '注册并登录' : '登录并进入工作台' }} <RhIcon name="arrow"
        /></RhButton>
        <p class="muted">通过审核并绑定车辆后，选择运营城市即可接单。</p>
      </form>
    </section>
  </main>
</template>

<style scoped>
.login {
  margin: auto;
  display: grid;
  place-items: center;
}
section {
  width: min(100%, 1120px);
  display: grid;
  background: white;
  overflow: hidden;
}
header {
  display: flex;
  align-items: center;
  gap: 20px;
  height: 62px;
  padding: 0 24px;
  border-bottom: 1px solid var(--rh-line);
}
.terminal {
  font-size: 13px;
  color: var(--rh-text-2);
  padding-left: 16px;
  border-left: 1px solid var(--rh-line);
}
.scene {
  background: 67% center / cover url('../../../../d/src/brand/xian.webp');
  height: 46vw;
}
form {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 24px 26px;
}
h1 {
  margin: 0 0 4px;
  font-size: 19px;
}
.field {
  display: grid;
  gap: 6px;
  font-size: 14px;
}
label span,
small {
  color: var(--rh-text-2);
  font-size: 12px;
  line-height: 1.5;
}
.error {
  color: var(--rh-danger);
}
.ok {
  color: var(--rh-success);
}
.secret {
  position: relative;
}
.secret input {
  padding-right: 44px;
}
input[aria-invalid='true'] {
  border-color: var(--rh-danger);
}
input {
  width: 100%;
  min-width: 0;
  height: 46px;
  padding: 0 14px;
  background: var(--rh-bg-page);
  color: var(--rh-text-1);
  border: 1px solid var(--rh-line);
  border-radius: 9px;
}
.eye {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 44px;
  height: 46px;
  color: var(--rh-text-2);
}
.register {
  color: var(--rh-primary-press);
  font-size: 14px;
  min-height: 36px;
}
.muted {
  margin: 0;
  padding-top: 14px;
  border-top: 1px dashed var(--rh-line);
  font-size: 12px;
  line-height: 1.7;
}
@media (max-width: 819px) {
  .login,
  section {
    min-height: 100%;
  }
  section {
    align-content: start;
    padding-bottom: var(--rh-safe-bottom);
  }
  .scene.compact {
    height: min(35vw, 190px);
    background-position: 67% 86%;
  }
  form {
    padding: 20px;
    gap: 14px;
  }
  input {
    font-size: 16px;
  }
}
@media (min-width: 820px) {
  .login {
    flex-shrink: 0;
  }
  section {
    grid-template-columns: minmax(352px, 39%) 1fr;
    border: 1px solid var(--rh-line);
    border-radius: 16px;
    box-shadow: var(--rh-shadow-card);
  }
  header {
    grid-column: span 2;
    padding: 0 34px;
    height: 68px;
  }
  form {
    grid-area: 2/1;
    padding: 32px 34px;
  }
  .scene {
    height: auto;
    background-position: 77% center;
  }
  .scene.compact {
    background-position: 81% center;
  }
}
</style>
