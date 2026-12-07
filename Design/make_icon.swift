import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

// Usage: swift make_icon.swift out.png            app icon
//        swift make_icon.swift out.png --logo     battery alone on transparent ground, cropped,
//                                                  for the launch screen
let logo = CommandLine.arguments.contains("--logo")
let S = 1024
let cs = CGColorSpace(name: CGColorSpace.sRGB)!
let ctx = CGContext(data: nil, width: S, height: S, bitsPerComponent: 8, bytesPerRow: 0, space: cs,
                    bitmapInfo: (logo ? CGImageAlphaInfo.premultipliedLast : CGImageAlphaInfo.noneSkipLast).rawValue)!
// flip to top-left origin
ctx.translateBy(x: 0, y: CGFloat(S)); ctx.scaleBy(x: 1, y: -1)

func rgb(_ hex: UInt32, _ a: CGFloat = 1) -> CGColor {
    CGColor(colorSpace: cs, components: [CGFloat((hex >> 16) & 0xFF) / 255, CGFloat((hex >> 8) & 0xFF) / 255, CGFloat(hex & 0xFF) / 255, a])!
}
func rrect(_ r: CGRect, _ rad: CGFloat) -> CGPath { CGPath(roundedRect: r, cornerWidth: rad, cornerHeight: rad, transform: nil) }

// Background
if !logo {
let bg = CGGradient(colorsSpace: cs, colors: [rgb(0x1A2744), rgb(0x060912)] as CFArray, locations: [0, 1])!
ctx.drawLinearGradient(bg, start: CGPoint(x: 0, y: 0), end: CGPoint(x: 0, y: S), options: [])
// Soft glow behind the pack
let glow = CGGradient(colorsSpace: cs, colors: [rgb(0x2DD4BF, 0.28), rgb(0x2DD4BF, 0)] as CFArray, locations: [0, 1])!
ctx.drawRadialGradient(glow, startCenter: CGPoint(x: 512, y: 512), startRadius: 0,
                       endCenter: CGPoint(x: 512, y: 512), endRadius: 520, options: [])
}

// Battery body, centred on its own: the terminal sticks out to the right of the middle, which
// looks balanced, while centring body and terminal together made the icon look pushed left.
let body = CGRect(x: 192, y: 312, width: 640, height: 400)
let lw: CGFloat = 28
ctx.setStrokeColor(rgb(0xF4F7FB)); ctx.setLineWidth(lw)
ctx.addPath(rrect(body, 88)); ctx.strokePath()
// Terminal
ctx.setFillColor(rgb(0xF4F7FB))
ctx.addPath(rrect(CGRect(x: body.maxX + lw / 2 + 10, y: 512 - 72, width: 36, height: 144), 16)); ctx.fillPath()

// Cells (heatmap)
let palette: [[UInt32]] = [
    [0x2DD4BF, 0x34D399, 0x34D399, 0x4ADE80],
    [0x22D3EE, 0x34D399, 0xA3E635, 0xFBBF24],
    [0x2DD4BF, 0x2DD4BF, 0x34D399, 0xA3E635],
]
let inset: CGFloat = 48, gap: CGFloat = 20
let area = body.insetBy(dx: inset, dy: inset)
let cw = (area.width - 3 * gap) / 4, ch = (area.height - 2 * gap) / 3
for (r, row) in palette.enumerated() {
    for (c, hex) in row.enumerated() {
        let rect = CGRect(x: area.minX + CGFloat(c) * (cw + gap), y: area.minY + CGFloat(r) * (ch + gap), width: cw, height: ch)
        ctx.saveGState()
        ctx.addPath(rrect(rect, 22)); ctx.clip()
        ctx.setFillColor(rgb(hex)); ctx.fill(rect)
        // subtle top highlight
        let hl = CGGradient(colorsSpace: cs, colors: [rgb(0xFFFFFF, 0.28), rgb(0xFFFFFF, 0)] as CFArray, locations: [0, 1])!
        ctx.drawLinearGradient(hl, start: CGPoint(x: 0, y: rect.minY), end: CGPoint(x: 0, y: rect.maxY), options: [])
        ctx.restoreGState()
    }
}

// The logo is cut symmetrically around the body (the terminal ends at x 892, plus a margin), so
// that the body sits in the middle of the launch screen as well.
let img = logo ? ctx.makeImage()!.cropping(to: CGRect(x: 116, y: 284, width: 792, height: 456))! : ctx.makeImage()!
let url = URL(fileURLWithPath: CommandLine.arguments[1])
let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
CGImageDestinationAddImage(dest, img, nil)
CGImageDestinationFinalize(dest)
