<script setup lang="ts">
defineProps<{ open: boolean }>()
const emit = defineEmits<{ close: [] }>()

const rows = [
  ['⌘K / Ctrl+K', '打开命令菜单'],
  ['/', '搜索当前任务列表'],
  ['C', '创建任务'],
  ['J / K', '在任务列表里上下移动'],
  ['Enter', '打开当前任务'],
  ['Esc', '关闭详情、菜单或弹层'],
  ['G 然后 H', '去首页'],
  ['G 然后 T', '去任务'],
  ['G 然后 I', '去待确认队列'],
  ['G 然后 R', '去发布计划'],
  ['G 然后 M', '去成员'],
  ['?', '打开这份快捷键'],
]
</script>

<template>
  <div v-if="open" class="help-mask" @pointerdown.self="emit('close')">
    <section class="help" role="dialog" aria-modal="true" aria-labelledby="shortcut-title">
      <header>
        <h2 id="shortcut-title">快捷键</h2>
        <button type="button" @click="emit('close')">关闭</button>
      </header>
      <dl>
        <div v-for="row in rows" :key="row[0]">
          <dt>{{ row[0] }}</dt>
          <dd>{{ row[1] }}</dd>
        </div>
      </dl>
    </section>
  </div>
</template>

<style scoped>
.help-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
  display: grid;
  place-items: center;
  padding: 16px;
  background: rgb(26 31 28 / 28%);
}

.help {
  width: min(440px, 100%);
  padding: 18px 18px 8px;
  border: 1px solid var(--line);
  border-radius: 14px;
  background: var(--surface);
}

header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

h2 {
  margin: 0;
  font-size: 18px;
}

button {
  border: 0;
  background: transparent;
  color: var(--muted);
  cursor: pointer;
}

dl {
  margin: 0;
}

dl div {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  padding: 8px 0;
  border-top: 1px solid var(--line);
}

dt {
  font-variant-numeric: tabular-nums;
  font-weight: 650;
}

dd {
  margin: 0;
  color: var(--muted);
}
</style>
