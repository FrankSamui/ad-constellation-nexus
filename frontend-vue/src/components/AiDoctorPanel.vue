<template>
  <Teleport to="body">
    <button
      v-if="!opened"
      class="ai-doctor-edge-button"
      type="button"
      :aria-label="t('打开 AI 医生')"
      @click="opened = true"
    >
      <el-icon><FirstAidKit /></el-icon>
      <span>{{ t('AI 医生') }}</span>
      <i v-if="streaming" class="edge-pulse"></i>
    </button>

    <section v-else class="ai-doctor-panel" :aria-label="t('AI 医生聊天窗口')">
      <header class="ai-doctor-header">
        <div class="ai-doctor-title">
          <span class="doctor-icon"><el-icon><FirstAidKit /></el-icon></span>
          <div>
            <strong>{{ t('AI 医生') }}</strong>
            <small>{{ headerStatus }}</small>
          </div>
        </div>
        <el-button circle text :aria-label="t('折叠 AI 医生')" @click="opened = false">
          <el-icon><ArrowRight /></el-icon>
        </el-button>
      </header>

      <div ref="messageArea" class="ai-doctor-messages">
        <div class="message-row assistant">
          <div class="message-bubble welcome">
            {{ t('我可以解读当前预测中的非图像结果，并继续回答相关问题。') }}
            <el-button
              class="interpret-button"
              type="primary"
              :disabled="streaming || limitReached"
              @click="requestInterpretation"
            >
              {{ t('解读当前结果') }}
            </el-button>
          </div>
        </div>

        <div
          v-for="item in messages"
          :key="item.id"
          class="message-row"
          :class="item.role"
        >
          <div class="message-bubble" :class="[`status-${item.status}`]">
            <div v-if="item.role === 'assistant' && !item.content && item.status === 'streaming'" class="thinking-line">
              <span class="thinking-dots"><i></i><i></i><i></i></span>
              {{ item.stage === 'thinking' ? t('正在分析预测结果…') : t('正在组织回答…') }}
            </div>
            <div v-else class="message-content" v-html="renderMessage(item.content)"></div>
            <div v-if="item.status === 'interrupted'" class="message-state">{{ t('回答已中止') }}</div>
            <div v-else-if="item.status === 'error'" class="message-state error">{{ item.error }}</div>
          </div>
        </div>
      </div>

      <div v-if="lastRetryable" class="retry-row">
        <el-button size="small" plain :disabled="streaming || limitReached" @click="retryLast">{{ t('重新生成') }}</el-button>
      </div>

      <div class="ai-doctor-composer">
        <el-input
          v-model="input"
          type="textarea"
          :rows="2"
          resize="none"
          maxlength="2000"
          show-word-limit
          :disabled="streaming || limitReached"
          :placeholder="t('继续询问当前预测结果…')"
          @keydown.enter.exact.prevent="sendInput"
        />
        <div class="composer-actions">
          <span>{{ requestCount }}{{ t('/20 轮') }}</span>
          <el-button v-if="streaming" type="danger" plain @click="stopGeneration">{{ t('停止生成') }}</el-button>
          <el-button v-else type="primary" :disabled="!input.trim() || limitReached" @click="sendInput">{{ t('发送') }}</el-button>
        </div>
      </div>
      <footer>{{ t('内容由AI生成，不能代替医生判断') }}</footer>
    </section>
  </Teleport>
</template>

<script setup>
import { t } from '@/i18n'
import { computed, nextTick, onBeforeUnmount, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { streamAiDoctorChat } from '@/api/aiDoctor'

const props = defineProps({
  taskId: { type: Number, required: true },
})

const opened = ref(false)
const messages = ref([])
const completedTurns = ref([])
const input = ref('')
const streaming = ref(false)
const currentStage = ref('idle')
const requestCount = ref(0)
const messageArea = ref()
let abortController = null
let sequence = 0
let lastQuestion = ''

const limitReached = computed(() => requestCount.value >= 20)
const headerStatus = computed(() => {
  if (!streaming.value) return limitReached.value ? t('已达到本页对话上限') : t('当前预测会话')
  return currentStage.value === 'thinking' ? t('深度思考中') : t('正在回答')
})
const lastRetryable = computed(() => {
  const last = messages.value.at(-1)
  return last?.role === 'assistant' && ['error', 'interrupted'].includes(last.status) && Boolean(lastQuestion)
})

function requestInterpretation() {
  startRequest(t('请解读当前预测结果。'))
}

function sendInput() {
  const question = input.value.trim()
  if (!question) return
  input.value = ''
  startRequest(question)
}

function retryLast() {
  if (lastQuestion) startRequest(lastQuestion)
}

async function startRequest(question) {
  if (streaming.value || limitReached.value) return
  const cleanQuestion = String(question || '').trim()
  if (!cleanQuestion) return

  requestCount.value += 1
  lastQuestion = cleanQuestion
  const turnId = ++sequence
  const userMessage = { id: `u-${turnId}`, role: 'user', content: cleanQuestion, status: 'complete' }
  const assistantMessage = reactive({
    id: `a-${turnId}`,
    role: 'assistant',
    content: '',
    status: 'streaming',
    stage: 'thinking',
    error: '',
  })
  messages.value.push(userMessage, assistantMessage)
  streaming.value = true
  currentStage.value = 'thinking'
  abortController = new AbortController()
  await scrollToBottom()

  try {
    await streamAiDoctorChat({
      predictionId: props.taskId,
      message: cleanQuestion,
      history: completedTurns.value.flatMap(turn => [
        { role: 'user', content: turn.user },
        { role: 'assistant', content: turn.assistant },
      ]),
      signal: abortController.signal,
      onEvent: ({ event, data }) => {
        if (event === 'status') {
          const stage = data?.stage === 'answering' ? 'answering' : 'thinking'
          currentStage.value = stage
          assistantMessage.stage = stage
        } else if (event === 'delta') {
          assistantMessage.content += String(data?.text || '')
          assistantMessage.stage = 'answering'
          currentStage.value = 'answering'
        } else if (event === 'error') {
          throw new Error(data?.message || t('AI 医生回答失败'))
        } else if (event === 'done') {
          assistantMessage.status = 'complete'
        }
        scrollToBottom()
      },
    })
    if (assistantMessage.status === 'streaming') assistantMessage.status = 'complete'
    if (!assistantMessage.content.trim()) throw new Error(t('模型未返回有效回答'))
    completedTurns.value.push({ user: cleanQuestion, assistant: assistantMessage.content })
  } catch (error) {
    if (error?.name === 'AbortError') {
      assistantMessage.status = 'interrupted'
    } else {
      assistantMessage.status = 'error'
      assistantMessage.error = error?.message || t('AI 医生回答失败')
      if (!assistantMessage.content) assistantMessage.content = t('本次回答未完成。')
      ElMessage.error(assistantMessage.error)
      if (error?.status === 401) {
        window.setTimeout(() => { location.href = '/login' }, 600)
      }
    }
  } finally {
    streaming.value = false
    currentStage.value = 'idle'
    abortController = null
    await scrollToBottom()
  }
}

function stopGeneration() {
  abortController?.abort()
}

async function scrollToBottom() {
  await nextTick()
  const element = messageArea.value
  if (element) element.scrollTop = element.scrollHeight
}

function renderMessage(value) {
  const escaped = String(value || '')
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#039;')
  return escaped
    .replace(/^#{1,4}\s+(.+)$/gm, '<strong class="md-heading">$1</strong>')
    .replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
    .replace(/^[-*]\s+(.+)$/gm, '• $1')
    .replace(/\n/g, '<br>')
}

onBeforeUnmount(() => {
  abortController?.abort()
  messages.value = []
  completedTurns.value = []
})
</script>

<style scoped>
.ai-doctor-edge-button {
  position: fixed;
  z-index: 1900;
  top: 48%;
  right: 0;
  width: 42px;
  min-height: 126px;
  padding: 12px 8px;
  border: 0;
  border-radius: 14px 0 0 14px;
  background: linear-gradient(180deg, #176b87, #214e79);
  box-shadow: 0 10px 28px rgba(15, 44, 72, .28);
  color: white;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
}
.ai-doctor-edge-button .el-icon { font-size: 20px; }
.ai-doctor-edge-button span { writing-mode: vertical-rl; letter-spacing: 2px; font-size: 13px; }
.edge-pulse { width: 7px; height: 7px; border-radius: 50%; background: #90f2d0; animation: edge-pulse 1.1s infinite; }
@keyframes edge-pulse { 50% { opacity: .25; transform: scale(.72); } }
.ai-doctor-panel {
  position: fixed;
  z-index: 1900;
  right: 18px;
  bottom: 18px;
  width: 440px;
  height: min(720px, calc(100vh - 96px));
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto auto auto;
  overflow: hidden;
  border: 1px solid #cbd8e5;
  border-radius: 16px;
  background: #f7fafc;
  box-shadow: 0 22px 58px rgba(19, 42, 67, .28);
}
.ai-doctor-header { display: flex; align-items: center; justify-content: space-between; padding: 13px 14px; color: white; background: linear-gradient(120deg, #153f62, #176b87); }
.ai-doctor-title { display: flex; align-items: center; gap: 10px; }
.ai-doctor-title > div { display: flex; flex-direction: column; gap: 2px; }
.ai-doctor-title strong { font-size: 15px; }
.ai-doctor-title small { color: #cce4ed; font-size: 11px; }
.doctor-icon { width: 34px; height: 34px; display: grid; place-items: center; border-radius: 10px; background: rgba(255,255,255,.15); font-size: 18px; }
.ai-doctor-header :deep(.el-button) { color: white; }
.ai-doctor-messages { overflow-y: auto; padding: 16px 14px 10px; scroll-behavior: smooth; }
.message-row { display: flex; margin-bottom: 12px; }
.message-row.user { justify-content: flex-end; }
.message-row.assistant { justify-content: flex-start; }
.message-bubble { max-width: 88%; padding: 10px 12px; border-radius: 13px; font-size: 13px; line-height: 1.65; word-break: break-word; }
.message-row.user .message-bubble { color: white; background: #246b8a; border-bottom-right-radius: 4px; }
.message-row.assistant .message-bubble { color: #26384a; background: white; border: 1px solid #dde6ee; border-bottom-left-radius: 4px; }
.message-bubble.welcome { display: grid; gap: 10px; }
.interpret-button { justify-self: start; }
.message-content :deep(.md-heading) { display: inline-block; margin-top: 5px; color: #173c59; }
.message-state { margin-top: 7px; color: #8492a0; font-size: 11px; }
.message-state.error { color: #c45656; }
.status-interrupted { opacity: .86; }
.thinking-line { display: flex; align-items: center; gap: 8px; color: #607487; }
.thinking-dots { display: inline-flex; gap: 3px; }
.thinking-dots i { width: 5px; height: 5px; border-radius: 50%; background: #3a7b98; animation: dot 1.1s infinite; }
.thinking-dots i:nth-child(2) { animation-delay: .14s; }
.thinking-dots i:nth-child(3) { animation-delay: .28s; }
@keyframes dot { 0%, 70%, 100% { opacity: .25; transform: translateY(0); } 35% { opacity: 1; transform: translateY(-3px); } }
.retry-row { padding: 0 14px 8px; }
.ai-doctor-composer { padding: 10px 12px 8px; border-top: 1px solid #e1e8ef; background: white; }
.composer-actions { display: flex; align-items: center; justify-content: space-between; margin-top: 8px; }
.composer-actions span { color: #8391a0; font-size: 11px; }
.ai-doctor-panel footer { padding: 0 12px 10px; text-align: center; color: #8a97a4; background: white; font-size: 10px; }
@media (max-height: 700px) { .ai-doctor-panel { height: calc(100vh - 36px); } }
</style>
