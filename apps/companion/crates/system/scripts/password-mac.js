ObjC.import('Foundation')
ObjC.import('OpenDirectory')
function run(argv) {
  var data = $.NSFileHandle.fileHandleWithStandardInput.readDataToEndOfFile
  var password = $.NSString.alloc.initWithDataEncoding(data, $.NSUTF8StringEncoding)
  var node = $.ODNode.nodeWithSessionTypeError($.ODSession.defaultSession, 0x2200, $())
  var record = node.recordWithRecordTypeNameAttributesError('dsRecTypeStandard:Users', $(argv[0]), $(), $())
  if (!record || record.isNil()) return 'NO'
  return record.verifyPasswordError(password, $()) ? 'OK' : 'NO'
}
