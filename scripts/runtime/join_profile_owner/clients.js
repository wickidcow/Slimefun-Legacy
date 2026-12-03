'use strict'

// Real offline wire clients. The Java probe observes native login/quit events.
// All dependency bytes come from live_identity_monitor's existing reviewed lock.
const path = require('node:path')
const { createRequire } = require('node:module')
const readline = require('node:readline')
const [portText, version, dependencyDirectory] = process.argv.slice(2)
const port = Number(portText)
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid loopback port')
if (!['1.21.11', '26.1'].includes(version)) throw new Error('Unreviewed wire protocol')
const lockedRequire = createRequire(path.resolve(dependencyDirectory, 'package.json'))
const protocol = lockedRequire('minecraft-protocol')
if (lockedRequire('minecraft-protocol/package.json').version !== '1.68.0') {
  throw new Error('Unexpected Minecraft protocol dependency')
}
const wireData = lockedRequire('minecraft-data')(version)
if (!wireData || !wireData.version || wireData.version.minecraftVersion !== version) {
  throw new Error('Exact native wire version is unavailable in the pinned dependency')
}
const names = new Set(['JoinWarmProbe', 'JoinColdProbe', 'JoinQuitProbe'])
const clients = new Map()
const closing = new Set()
let failed = false
let stopping = false

function emit (event, name, detail = '') {
  console.log(`JOIN_PROFILE_CLIENT_${event} ${name}${detail ? ' ' + detail : ''}`)
}

function connect (name) {
  if (!names.has(name) || clients.has(name) || stopping) throw new Error('Unexpected or duplicate client')
  const client = protocol.createClient({
    host: '127.0.0.1', port, username: name, version, auth: 'offline',
    disableChatSigning: true, clientSettings: { viewDistance: 2, enableServerListing: false }
  })
  clients.set(name, client)
  client.on('login', () => emit('LOGIN', name))
  client.on('position', packet => client.write('teleport_confirm', { teleportId: packet.teleportId }))
  client.on('error', error => { failed = true; emit('ERROR', name, String(error)) })
  client.on('kick_disconnect', packet => { failed = true; emit('KICK', name, JSON.stringify(packet)) })
  client.on('end', reason => {
    if (!closing.has(name)) { failed = true; emit('UNEXPECTED_END', name, String(reason)) }
    else emit('END', name)
  })
}

function close (name) {
  if (!clients.has(name) || closing.has(name)) throw new Error('Unexpected duplicate client close')
  closing.add(name)
  clients.get(name).end('Disposable join-profile fixture complete')
}

function stop () {
  if (stopping) return
  stopping = true
  for (const name of clients.keys()) if (!closing.has(name)) close(name)
  setTimeout(() => process.exit(failed ? 1 : 0), 750)
}

const input = readline.createInterface({ input: process.stdin })
input.on('line', line => {
  try {
    const command = JSON.parse(line)
    if (command.action === 'connect') connect(command.name)
    else if (command.action === 'close') close(command.name)
    else if (command.action === 'stop') stop()
    else throw new Error('Unknown client control command')
  } catch (error) {
    failed = true
    emit('ERROR', 'controller', String(error))
    stop()
  }
})
input.on('close', () => { if (!stopping) { failed = true; stop() } })
process.on('SIGTERM', () => { failed = true; stop() })
process.on('SIGINT', () => { failed = true; stop() })
emit('READY', version, 'minecraft-protocol=1.68.0')
