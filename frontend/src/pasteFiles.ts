export function clipboardFiles(data: DataTransfer | null): File[] {
  if (!data) return []
  const fromItems: File[] = []
  for (const item of data.items ?? []) {
    if (item.kind !== 'file') continue
    const file = item.getAsFile()
    if (file) fromItems.push(file)
  }
  return fromItems.length ? fromItems : Array.from(data.files ?? [])
}

export function namedPaste(file: File): File {
  const type = (file.type || '').toLowerCase()
  const image = type.startsWith('image/')
  const generic = !file.name || file.name === 'blob' || (image && /^image\.(png|jpe?g|gif|webp)$/i.test(file.name))
  if (!generic || !image) return file
  const ext = type.includes('jpeg') ? 'jpg' : type.includes('webp') ? 'webp' : type.includes('gif') ? 'gif' : 'png'
  const now = new Date()
  const stamp = [now.getHours(), now.getMinutes(), now.getSeconds(), now.getMilliseconds()]
    .map((part, index) => String(part).padStart(index === 3 ? 3 : 2, '0'))
    .join('')
  return new File([file], `图片-${stamp}.${ext}`, { type: type || 'image/png' })
}

export function picture(name: string) {
  return /\.(png|jpe?g|gif|webp)(\?|$)/i.test(name)
}
