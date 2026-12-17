<script setup lang="ts">
import { computed } from 'vue'
import { directory } from '@/data/people'
import { statusTone, type Task } from '@/data/tasks'
import { workload } from '@/data/workload'

const props = defineProps<{
  tasks: Task[]
  showIdle: boolean
  selected: string | null
}>()

const emit = defineEmits<{
  open: [task: Task]
}>()

const load = computed(() => workload(props.tasks, directory.value, props.showIdle))
</script>

<template>
  <section class="load" aria-label="成员视图">
    <p class="summary">
      <strong>{{ load.busy }}</strong> 人有任务
      <span>{{ load.tasks }} 个任务</span>
      <span v-if="load.unassigned.length > 0">{{ load.unassigned.length }} 个未分配</span>
    </p>
    <div class="columns">
      <article v-if="load.unassigned.length > 0" class="person idle-pool">
        <header>
          <h2>未分配</h2>
          <b>{{ load.unassigned.length }}</b>
        </header>
        <ul>
          <li v-for="task in load.unassigned" :key="task.code">
            <button type="button" :class="{ on: selected === task.code }" @click="emit('open', task)">
              <span class="code">#{{ task.code }}</span>
              <span class="desc">{{ task.description }}</span>
              <span class="state" :class="statusTone(task.status)">{{ task.stage }} · {{ task.status }}</span>
            </button>
          </li>
        </ul>
      </article>
      <article v-for="person in load.people" :key="person.key" class="person" :class="{ free: person.tasks.length === 0 }">
        <header>
          <h2>
            <span class="avatar" aria-hidden="true">{{ person.name.slice(0, 1) }}</span>
            {{ person.name }}
          </h2>
          <b>{{ person.tasks.length }}</b>
        </header>
        <p v-if="person.tasks.length === 0" class="none">当前没有负责的任务。</p>
        <ul v-else>
          <li v-for="task in person.tasks" :key="task.code">
            <button type="button" :class="{ on: selected === task.code }" @click="emit('open', task)">
              <span class="code">#{{ task.code }}</span>
              <span class="desc">{{ task.description }}</span>
              <span class="state" :class="statusTone(task.status)">{{ task.stage }} · {{ task.status }}</span>
            </button>
          </li>
        </ul>
      </article>
    </div>
    <p v-if="load.people.length === 0 && load.unassigned.length === 0" class="none">这个范围里还没有人负责任务。</p>
  </section>
</template>

<style scoped>
.load {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  gap: 12px;
}

.summary {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
  margin: 0;
  color: var(--muted);
  font-size: 13px;
}

.summary strong {
  color: var(--ink);
  font-weight: 650;
}

.columns {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 12px;
  flex: 1;
  min-height: 0;
  overflow: auto;
  align-content: start;
  padding-bottom: 8px;
}

.person {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: 16px;
  background: var(--surface);
}

.person.free {
  background: transparent;
}

.idle-pool {
  border-color: var(--warn);
}

header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

h2 {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  min-width: 0;
  font-size: 15px;
  font-weight: 650;
}

header b {
  font-variant-numeric: tabular-nums;
  font-size: 18px;
}

.avatar {
  display: grid;
  place-items: center;
  flex: none;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

ul {
  display: grid;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
}

button {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 2px 8px;
  width: 100%;
  padding: 8px;
  border: 0;
  border-radius: 10px;
  background: var(--paper);
  color: inherit;
  text-align: left;
  cursor: pointer;
}

button.on {
  outline: 2px solid var(--accent);
}

.code {
  font-variant-numeric: tabular-nums;
  font-weight: 650;
}

.desc {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.state {
  grid-column: 1 / -1;
  justify-self: start;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
}

.state.proposal {
  background: #e7eef8;
  color: #2451a3;
}

.state.wait {
  background: var(--warn-soft);
  color: var(--warn);
}

.state.done {
  background: #e7f6ee;
  color: #0b7a45;
}

.state.muted {
  background: #eeeae3;
  color: var(--muted);
}

.none {
  margin: 0;
  color: var(--muted);
  font-size: 13px;
}
</style>
