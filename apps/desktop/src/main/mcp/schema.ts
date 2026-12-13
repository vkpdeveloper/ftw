// The small part of JSON Schema the tools use, and a lenient check of a tool's arguments against it.

export interface PropSchema {
  type: 'string' | 'integer' | 'number' | 'boolean'
  description?: string
  enum?: readonly string[]
  minimum?: number
  maximum?: number
  minLength?: number
  maxLength?: number
  default?: string | number | boolean
}

export interface ObjectSchema {
  type: 'object'
  properties: Record<string, PropSchema>
  required?: readonly string[]
  additionalProperties: false
}

export type Checked = { ok: true; args: Record<string, unknown> } | { ok: false; error: string }

/**
 * The arguments, checked and lightly mended: a number or a true/false sent as
 * text becomes one, and null counts as left out, as some clients send them so.
 * The error says what to send instead.
 */
export function checkArgs(schema: ObjectSchema, raw: unknown): Checked {
  if (raw === undefined || raw === null) raw = {}
  if (typeof raw !== 'object' || Array.isArray(raw)) return { ok: false, error: 'Arguments must be an object.' }
  const args: Record<string, unknown> = {}
  const names = Object.keys(schema.properties)
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    const prop = Object.hasOwn(schema.properties, key) ? schema.properties[key] : undefined
    if (!prop) return { ok: false, error: names.length ? `Unknown argument "${key}". This tool takes: ${names.join(', ')}.` : `Unknown argument "${key}". This tool takes no arguments.` }
    if (value === null || value === undefined) continue
    const mended = mend(prop, value)
    const problem = mended === undefined ? `should be ${typeWords(prop)}` : problemWith(prop, mended)
    if (problem) return { ok: false, error: `"${key}" ${problem}.` }
    args[key] = mended
  }
  for (const key of schema.required ?? []) {
    if (args[key] === undefined) return { ok: false, error: `"${key}" is required: ${schema.properties[key]?.description ?? ''}`.trim() }
  }
  return { ok: true, args }
}

function typeWords(prop: PropSchema): string {
  if (prop.enum) return `one of ${prop.enum.map((v) => JSON.stringify(v)).join(', ')}`
  return prop.type === 'integer' ? 'a whole number' : prop.type === 'number' ? 'a number' : prop.type === 'boolean' ? 'true or false' : 'text'
}

function mend(prop: PropSchema, value: unknown): unknown {
  switch (prop.type) {
    case 'string':
      return typeof value === 'string' ? value : typeof value === 'number' && !prop.enum ? String(value) : undefined
    case 'boolean':
      if (typeof value === 'boolean') return value
      if (value === 'true') return true
      if (value === 'false') return false
      return undefined
    case 'integer':
    case 'number': {
      const n = typeof value === 'number' ? value : typeof value === 'string' && value.trim() !== '' ? Number(value) : NaN
      if (!Number.isFinite(n)) return undefined
      if (prop.type === 'integer' && !Number.isInteger(n)) return undefined
      return n
    }
  }
}

function problemWith(prop: PropSchema, value: unknown): string | null {
  if (prop.enum && !prop.enum.includes(value as string)) return `should be ${typeWords(prop)}`
  if (typeof value === 'number') {
    if (prop.minimum !== undefined && value < prop.minimum) return `should be at least ${prop.minimum}`
    if (prop.maximum !== undefined && value > prop.maximum) return `should be at most ${prop.maximum}`
  }
  if (typeof value === 'string') {
    if (prop.minLength !== undefined && value.length < prop.minLength) return prop.minLength === 1 ? 'should not be empty' : `should be at least ${prop.minLength} characters`
    if (prop.maxLength !== undefined && value.length > prop.maxLength) return `should be at most ${prop.maxLength} characters`
  }
  return null
}
