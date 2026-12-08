// Release builds sign the macOS app with one self-signed certificate (see .github/workflows/desktop.yml).
// macOS ties Keychain and Local Network approvals to the signature, and an ad-hoc signature changes
// every build, so each update would ask again. A fixed certificate keeps the approvals across updates.
const { execFileSync } = require('node:child_process')

exports.default = async function sign({ app }) {
  const identity = process.env.CALMOS_SIGN_IDENTITY
  const keychain = process.env.CALMOS_SIGN_KEYCHAIN
  if (!identity || !keychain) throw new Error('CALMOS_SIGN_IDENTITY and CALMOS_SIGN_KEYCHAIN must be set')
  execFileSync('codesign', ['--force', '--deep', '--sign', identity, '--keychain', keychain, app], { stdio: 'inherit' })
  execFileSync('codesign', ['--verify', '--deep', '--strict', app], { stdio: 'inherit' })
}
