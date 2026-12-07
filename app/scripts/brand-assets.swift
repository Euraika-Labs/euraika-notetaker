// Makes every logo image from the two brand sources (macOS: swift app/scripts/brand-assets.swift <horizontal logo> <square app icon>).
// <horizontal logo>: the hexagon and "Euraika Notetaker" on black. <square app icon>: the full logo on black, 1024×1024 (iOS AppIcon).
// The hexagon is cut from the horizontal logo and its black made transparent, so it sits on light and dark alike.
import AppKit
import CoreGraphics

let args = CommandLine.arguments
guard args.count == 3 else { FileHandle.standardError.write("usage: brand-assets.swift <horizontal logo> <square app icon>\n".data(using: .utf8)!); exit(2) }
let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()

func load(_ path: String) -> CGImage {
  guard let src = CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil), let img = CGImageSourceCreateImageAtIndex(src, 0, nil) else { fatalError("can't read \(path)") }
  return img
}
func rgba(_ img: CGImage) -> (bytes: [UInt8], w: Int, h: Int) {
  let w = img.width, h = img.height
  var bytes = [UInt8](repeating: 0, count: w * h * 4)
  let ctx = CGContext(data: &bytes, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
  ctx.draw(img, in: CGRect(x: 0, y: 0, width: w, height: h))
  return (bytes, w, h)
}
func image(_ bytes: [UInt8], _ w: Int, _ h: Int) -> CGImage {
  var b = bytes
  let ctx = CGContext(data: &b, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
  return ctx.makeImage()!
}
/// a w×h canvas, transparent or filled, painted by draw() (CoreGraphics: y grows upwards)
func canvas(_ w: Int, _ h: Int, fill: CGColor? = nil, _ draw: (CGContext) -> Void) -> CGImage {
  let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
  ctx.interpolationQuality = .high
  if let fill { ctx.setFillColor(fill); ctx.fill(CGRect(x: 0, y: 0, width: w, height: h)) }
  draw(ctx)
  return ctx.makeImage()!
}
func save(_ img: CGImage, _ rel: String) {
  let url = root.appendingPathComponent(rel)
  let dest = CGImageDestinationCreateWithURL(url as CFURL, "public.png" as CFString, 1, nil)!
  CGImageDestinationAddImage(dest, img, nil)
  guard CGImageDestinationFinalize(dest) else { fatalError("can't write \(rel)") }
  print("wrote \(rel) \(img.width)×\(img.height)")
}
func scaled(_ img: CGImage, _ size: Int) -> CGImage { canvas(size, size) { $0.draw(img, in: CGRect(x: 0, y: 0, width: size, height: size)) } }

// 1. the hexagon: the bright pixels left of the divider line, its black turned to transparency
let logo = rgba(load(args[1]))
var minX = logo.w, minY = logo.h, maxX = 0, maxY = 0
let leftPart = logo.w * 31 / 100  // the hexagon sits in the left third, before the yellow divider
for y in 0..<logo.h { for x in 0..<leftPart {
  let i = (y * logo.w + x) * 4
  if max(logo.bytes[i], logo.bytes[i + 1], logo.bytes[i + 2]) > 90 { minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y) }
} }
let side = max(maxX - minX, maxY - minY) + 1
let pad = side / 20
let cut = side + 2 * pad, ox = (minX + maxX) / 2 - cut / 2, oy = (minY + maxY) / 2 - cut / 2
var mark = [UInt8](repeating: 0, count: cut * cut * 4)
for y in 0..<cut { for x in 0..<cut {
  let sx = ox + x, sy = oy + y
  guard sx >= 0, sy >= 0, sx < leftPart, sy < logo.h else { continue }
  let i = (sy * logo.w + sx) * 4, o = (y * cut + x) * 4
  let r = Double(logo.bytes[i]), g = Double(logo.bytes[i + 1]), b = Double(logo.bytes[i + 2])
  // black is the background: how bright a pixel is becomes how opaque it is; colour kept as is (premultiplied)
  var a = max(r, g, b) / 255
  a = a < 0.12 ? 0 : min(1, (a - 0.12) / 0.5)
  let k = a == 0 ? 0 : a / (max(r, g, b) / 255)
  mark[o] = UInt8(min(255, r * k)); mark[o + 1] = UInt8(min(255, g * k)); mark[o + 2] = UInt8(min(255, b * k)); mark[o + 3] = UInt8(a * 255)
} }
let hexagon = image(mark, cut, cut)
// for light backgrounds: the near-white faces in Euraika's navy (#001C3A to #003369 by shade); gold and blue stay
var navy = mark
for o in stride(from: 0, to: navy.count, by: 4) where navy[o + 3] > 0 {
  let a = Double(navy[o + 3]) / 255, r = Double(navy[o]) / a, g = Double(navy[o + 1]) / a, b = Double(navy[o + 2]) / a
  // white-to-lavender faces have a lot of red and of blue; gold has little blue, the bright blue face little red
  guard b > r - 25 else { continue }
  let w = min(1, max(0, (r - 80) / 70))  // how much of a white face this pixel is: blended, so edges stay soft
  guard w > 0 else { continue }
  let t = min(1, max(0, (255 - (r + g + b) / 3) / 90))  // dimmer faces a lighter navy, so the shading stays
  let nr = 0.0, ng = 28 + 23 * t, nb = 58 + 47 * t
  navy[o] = UInt8(min(255, (r * (1 - w) + nr * w) * a)); navy[o + 1] = UInt8(min(255, (g * (1 - w) + ng * w) * a)); navy[o + 2] = UInt8(min(255, (b * (1 - w) + nb * w) * a))
}
let hexagonOnLight = image(navy, cut, cut)
save(scaled(hexagon, 1024), "app/src/renderer/src/assets/euraika-mark.png")
save(scaled(hexagonOnLight, 1024), "app/src/renderer/src/assets/euraika-mark-light.png")

// 2. the menu bar: the hexagon (macOS uses its shape as a template), a red dot while recording, a wider canvas beside a title
let red = CGColor(srgbRed: 0.79, green: 0.19, blue: 0.27, alpha: 1)
func tray(_ size: Int, width: Int? = nil, recording: Bool = false, onLight: Bool = false) -> CGImage {
  canvas(width ?? size, size) { ctx in
    ctx.draw(onLight ? hexagonOnLight : hexagon, in: CGRect(x: 0, y: 0, width: size, height: size))
    if recording {
      let d = Double(size) * 0.42
      ctx.setBlendMode(.clear); ctx.fillEllipse(in: CGRect(x: Double(size) - d - 1, y: 0, width: d + 2, height: d + 2))
      ctx.setBlendMode(.normal); ctx.setFillColor(red); ctx.fillEllipse(in: CGRect(x: Double(size) - d, y: 1, width: d, height: d))
    }
  }
}
for (name, s) in [("tray", 22), ("tray@2x", 44)] { save(tray(s), "app/resources/\(name).png") }
for (name, s, w) in [("tray-titled", 22, 23), ("tray-titled@2x", 44, 46)] { save(tray(s, width: w), "app/resources/\(name).png") }
// Windows and Linux: plain names for a light taskbar, -dark for a dark one
for (suffix, light) in [("", true), ("-dark", false)] {
  save(tray(16, onLight: light), "app/resources/tray-color\(suffix).png"); save(tray(32, onLight: light), "app/resources/tray-color\(suffix)@2x.png")
  save(tray(16, recording: true, onLight: light), "app/resources/tray-recording\(suffix).png"); save(tray(32, recording: true, onLight: light), "app/resources/tray-recording\(suffix)@2x.png")
}

// 3. the app icon: the full logo on black. On the desktop in macOS's shape: a rounded square of 824/1024 with a soft
// shadow, as Apple's icon template has it (Windows and Linux use the same file). Android gets rounded corners only;
// iOS and watchOS round their square icons themselves.
let icon = load(args[2])
func desktop(_ size: Int) -> CGImage {
  canvas(size, size) { ctx in
    let s = Double(size), side = s * 824 / 1024, inset = (s - side) / 2
    let rect = CGRect(x: inset, y: inset + s * 6 / 1024, width: side, height: side)  // a little high, room for the shadow
    let shape = CGPath(roundedRect: rect, cornerWidth: side * 0.2237, cornerHeight: side * 0.2237, transform: nil)
    ctx.saveGState()
    ctx.setShadow(offset: CGSize(width: 0, height: -s * 8 / 1024), blur: s * 20 / 1024, color: CGColor(gray: 0, alpha: 0.35))
    ctx.addPath(shape); ctx.setFillColor(CGColor(gray: 0, alpha: 1)); ctx.fillPath()
    ctx.restoreGState()
    ctx.addPath(shape); ctx.clip(); ctx.draw(icon, in: rect)
  }
}
func rounded(_ size: Int) -> CGImage {
  canvas(size, size) { ctx in
    let r = CGRect(x: 0, y: 0, width: size, height: size)
    ctx.addPath(CGPath(roundedRect: r, cornerWidth: Double(size) * 0.2237, cornerHeight: Double(size) * 0.2237, transform: nil)); ctx.clip()
    ctx.draw(icon, in: r)
  }
}
for s in [16, 24, 32, 48, 64, 128, 256, 512, 1024] { save(desktop(s), "app/build/icons/\(s)x\(s).png") }
save(desktop(1024), "app/build/icon.png")
for name in ["favicon", "favicon-dark"] { save(desktop(256), "app/src/renderer/public/\(name).png") }
save(desktop(128), "app/src/renderer/public/prompt-icon-dark.png")  // beside build/icons/128x128.png in the call prompt
for (dpi, s) in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)] { save(rounded(s), "android/app/src/main/res/mipmap-\(dpi)/ic_launcher.png") }
save(scaled(icon, 1024), "ios/EuraikaNotetakerWatch/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
