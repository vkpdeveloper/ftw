ObjC.import('Cocoa')
ObjC.import('ApplicationServices')
function press(down) {
  var data1 = (@KEY@ << 16) | ((down ? 0xa : 0xb) << 8)
  var event = $.NSEvent.otherEventWithTypeLocationModifierFlagsTimestampWindowNumberContextSubtypeData1Data2(14, { x: 0, y: 0 }, down ? 0xa00 : 0xb00, 0, 0, $(), 8, data1, -1)
  $.CGEventPost(0, event.CGEvent)
}
press(true)
press(false)
