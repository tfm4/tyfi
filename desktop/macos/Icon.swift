import Cocoa
let directory = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
for size in [16,32,64,128,256,512,1024] {
    let rep = NSBitmapImageRep(bitmapDataPlanes:nil,pixelsWide:size,pixelsHigh:size,bitsPerSample:8,samplesPerPixel:4,hasAlpha:true,isPlanar:false,colorSpaceName:.deviceRGB,bytesPerRow:0,bitsPerPixel:0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep:rep)
    let side=CGFloat(size)
    NSColor(calibratedRed:0.14,green:0.36,blue:0.29,alpha:1).setFill()
    NSBezierPath(roundedRect:NSRect(x:side*0.06,y:side*0.06,width:side*0.88,height:side*0.88),xRadius:side*0.2,yRadius:side*0.2).fill()
    NSColor(calibratedRed: 0.96, green: 0.97, blue: 0.91, alpha: 1).setFill()
    let corners = side * 0.035
    let crossbar = NSRect(x: side * 0.25, y: side * 0.62, width: side * 0.50, height: side * 0.12)
    let stem = NSRect(x: side * 0.44, y: side * 0.26, width: side * 0.12, height: side * 0.42)
    NSBezierPath(roundedRect: crossbar, xRadius: corners, yRadius: corners).fill()
    NSBezierPath(roundedRect: stem, xRadius: corners, yRadius: corners).fill()

    NSColor(calibratedRed: 0.58, green: 0.79, blue: 0.69, alpha: 1).setFill()
    let dot = NSRect(x: side * 0.63, y: side * 0.26, width: side * 0.12, height: side * 0.12)
    NSBezierPath(ovalIn: dot).fill()
    NSGraphicsContext.restoreGraphicsState()
    let data=rep.representation(using:.png,properties:[:])!
    if [16,32,128,256,512].contains(size) {try data.write(to:directory.appendingPathComponent("icon_\(size)x\(size).png"))}
    let half=size/2
    if [16,32,128,256,512].contains(half) {try data.write(to:directory.appendingPathComponent("icon_\(half)x\(half)@2x.png"))}
}
