const { createHash, timingSafeEqual } = require('node:crypto')

module.exports = function reviewerAccess(req, res) {
  res.setHeader('Cache-Control', 'no-store')
  if (req.method !== 'POST') {
    res.setHeader('Allow', 'POST')
    return res.status(405).end()
  }
  const digest = process.env.PDF_PRINTER_REVIEW_SHA256
  if (!/^[a-f0-9]{64}$/.test(digest || '')) return res.status(503).end()
  const code = req.body?.code
  if (typeof code !== 'string' || code.length > 128) return res.status(403).end()
  const actual = createHash('sha256').update(code).digest()
  return res.status(timingSafeEqual(actual, Buffer.from(digest, 'hex')) ? 204 : 403).end()
}
