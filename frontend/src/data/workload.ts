import type { DirectoryPerson } from '@/data/people'
import type { Task } from '@/data/tasks'

export interface WorkloadPerson {
  key: string
  name: string
  tasks: Task[]
}

export interface Workload {
  people: WorkloadPerson[]
  unassigned: Task[]
  busy: number
  tasks: number
}

export function workload(tasks: Task[], directory: DirectoryPerson[], showIdle: boolean): Workload {
  const people = new Map<string, WorkloadPerson>()
  for (const member of directory) {
    const login = member.login.trim()
    if (!login || people.has(login)) continue
    people.set(login, { key: login, name: member.name.trim() || login, tasks: [] })
  }

  const unassigned: Task[] = []
  const counted = new Set<string>()
  for (const task of tasks) {
    if (task.status === '已驳回') continue
    const owners = assigned(task)
    if (owners.length === 0) {
      unassigned.push(task)
      counted.add(task.code)
      continue
    }
    const seen = new Set<string>()
    for (const owner of owners) {
      const person = resolve(owner, directory, people)
      if (seen.has(person.key)) continue
      seen.add(person.key)
      person.tasks.push(task)
    }
    counted.add(task.code)
  }

  const listed = [...people.values()]
    .filter((person) => showIdle || person.tasks.length > 0)
    .sort((a, b) => b.tasks.length - a.tasks.length || a.name.localeCompare(b.name, 'zh') || a.key.localeCompare(b.key))

  return {
    people: listed,
    unassigned,
    busy: listed.filter((person) => person.tasks.length > 0).length,
    tasks: counted.size,
  }
}

function assigned(task: Task): string[] {
  const listed = (task.owners ?? []).map((owner) => owner.trim()).filter(Boolean)
  if (listed.length > 0) return listed
  const owner = task.owner?.trim()
  return owner ? [owner] : []
}

function resolve(owner: string, directory: DirectoryPerson[], people: Map<string, WorkloadPerson>): WorkloadPerson {
  const known = directory.find((person) => person.login === owner || person.name === owner)
  const key = known?.login.trim() || owner
  const found = people.get(key)
  if (found) return found
  const created = { key, name: known?.name.trim() || owner, tasks: [] }
  people.set(key, created)
  return created
}
