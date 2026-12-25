ObjC.import('Foundation')
ObjC.import('CoreBluetooth')
var BURST = @BURST@
var SERVICE = '@SERVICE@'
var out = $.NSFileHandle.fileHandleWithStandardOutput
function say(text) { out.writeData($(text + '\n').dataUsingEncoding($.NSUTF8StringEncoding)) }
var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
function hex(data) {
  var text = data.base64EncodedStringWithOptions(0).js, bits = 0, value = 0, result = ''
  for (var i = 0; i < text.length; i++) {
    var c = B64.indexOf(text[i])
    if (c < 0) continue
    value = ((value << 6) | c) & 0xffffff
    bits += 6
    if (bits >= 8) {
      bits -= 8
      var b = (value >> bits) & 0xff
      result += (b < 16 ? '0' : '') + b.toString(16)
    }
  }
  return result
}
var ready = false
var best = {}
function scan(central) {
  var services = SERVICE ? $([$.CBUUID.UUIDWithString(SERVICE)]) : $()
  central.scanForPeripheralsWithServicesOptions(services, $({ kCBScanOptionAllowDuplicates: !BURST }))
}
ObjC.registerSubclass({
  name: 'CalmNearbyScanner',
  superclass: 'NSObject',
  protocols: ['CBCentralManagerDelegate'],
  methods: {
    'centralManagerDidUpdateState:': {
      types: ['void', ['id']],
      implementation: function (central) {
        var state = central.state
        ready = state === 5
        if (ready) {
          if (!BURST) scan(central)
          say('READY')
        } else if (state === 4) say('OFF bluetooth')
        else if (state === 3) say('OFF unauthorized')
        else if (state === 2) say('OFF unsupported')
      }
    },
    'centralManager:didDiscoverPeripheral:advertisementData:RSSI:': {
      types: ['void', ['id', 'id', 'id', 'id']],
      implementation: function (central, peripheral, advertisement, rssi) {
        var data = advertisement.objectForKey('kCBAdvDataManufacturerData')
        if (!data || data.isNil() || data.length !== 14) return
        var text = hex(data)
        if (text.slice(0, 4) !== 'ffff') return
        var token = text.slice(4), level = rssi.intValue
        if (!(token in best) || level > best[token]) best[token] = level
      }
    }
  }
})
function flush() {
  for (var token in best) say('ADV ffff ' + token + ' ' + best[token])
  best = {}
}
function wait(seconds) { $.NSRunLoop.currentRunLoop.runUntilDate($.NSDate.dateWithTimeIntervalSinceNow(seconds)) }
var delegate = $.CalmNearbyScanner.alloc.init
var manager = $.CBCentralManager.alloc.initWithDelegateQueue(delegate, $())
while (true) {
  if (BURST && ready) {
    scan(manager)
    wait(3)
    manager.stopScan
    flush()
    say('TICK')
    wait(9)
  } else {
    wait(2)
    flush()
  }
  say('TICK')
}
