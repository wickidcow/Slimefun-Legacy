'use strict'

// Same pinned wire26.1/test-only Via5.12.3 bridge pattern as reviewed SlimeTinker3fd20d42.
// Server-side fixture actions open actual Bukkit inventories; this client does not fake events.
const protocol = require('minecraft-protocol')
const packageVersion = require('minecraft-protocol/package.json').version
if (packageVersion !== '1.68.0') throw new Error('Unexpected Minecraft protocol dependency')
const port = Number(process.argv[2])
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid loopback port')
const clients = []
let stopping = false
let failed = false
for (const username of ['DoctorProbeA', 'DoctorProbeB']) {
  const client = protocol.createClient({
    host: '127.0.0.1', port, username, version: '26.1', auth: 'offline',
    disableChatSigning: true, clientSettings: { viewDistance: 2, enableServerListing: false }
  })
  clients.push(client)
  client.on('login', () => console.log(`LIVE_MONITOR_CLIENT_LOGIN ${username}`))
  client.on('position', packet => client.write('teleport_confirm', { teleportId: packet.teleportId }))
  client.on('error', error => {
    failed = true
    console.error(`LIVE_MONITOR_CLIENT_ERROR ${username}`, error)
  })
  client.on('end', reason => {
    if (!stopping) {
      failed = true
      console.error(`LIVE_MONITOR_CLIENT_ENDED ${username}: ${reason}`)
    }
  })
  client.on('kick_disconnect', packet => {
    failed = true
    console.error(`LIVE_MONITOR_CLIENT_KICK ${username}`, JSON.stringify(packet))
  })
}

function stop () {
  stopping = true
  for (const client of clients) client.end('Disposable source observation fixture complete')
  setTimeout(() => process.exit(failed ? 1 : 0), 500)
}
process.on('SIGTERM', stop)
process.on('SIGINT', stop)
