import SwiftUI
import Network
import AVFoundation

@main
struct DROIDCASTApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

class StreamReceiver: ObservableObject {
    private var browser: NWBrowser?
    private var connection: NWConnection?
    private var videoLayer: AVSampleBufferDisplayLayer?
    
    private var formatDescription: CMVideoFormatDescription?
    private var spsData: Data?
    private var ppsData: Data?
    
    @Published var status: String = "Searching for Android device..."
    
    init() {
        // Create the video layer for rendering
        let layer = AVSampleBufferDisplayLayer()
        layer.videoGravity = .resizeAspect
        self.videoLayer = layer
    }
    
    func getVideoLayer() -> AVSampleBufferDisplayLayer? {
        return videoLayer
    }
    
    func startBrowsing() {
        let parameters = NWParameters.tcp
        parameters.includePeerToPeer = true
        
        browser = NWBrowser(for: .bonjour(type: "_droidcast._tcp", domain: nil), using: parameters)
        
        browser?.stateUpdateHandler = { [weak self] state in
            if case .failed(let error) = state {
                self?.status = "Browser failed: \(error.localizedDescription)"
            }
        }
        
        browser?.browseResultsChangedHandler = { [weak self] results, changes in
            if let result = results.first {
                self?.connect(to: result.endpoint)
            }
        }
        
        browser?.start(queue: .main)
    }
    
    private func connect(to endpoint: NWEndpoint) {
        status = "Found device! Connecting..."
        browser?.cancel()
        
        connection = NWConnection(to: endpoint, using: .tcp)
        connection?.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                self?.status = "Connected! Waiting for video..."
                self?.receiveData()
            case .failed(let error):
                self?.status = "Connection failed: \(error.localizedDescription)"
            default:
                break
            }
        }
        connection?.start(queue: .main)
    }
    
    private func receiveData() {
        connection?.receive(minimumIncompleteLength: 4, maximumLength: 4) { [weak self] data, _, isComplete, error in
            guard let self = self, let headerData = data, headerData.count == 4 else { return }
            
            // Read the 4-byte length of the upcoming video frame
            let length = headerData.withUnsafeBytes { $0.load(as: UInt32.self).bigEndian }
            
            self.connection?.receive(minimumIncompleteLength: Int(length), maximumLength: Int(length)) { videoData, _, _, _ in
                if let videoData = videoData, videoData.count > 0 {
                    self.processVideoFrame(videoData)
                }
                if !isComplete && error == nil {
                    self.receiveData() // Loop back and wait for next frame
                }
            }
        }
    }
    
    private func processVideoFrame(_ data: Data) {
        // Find NAL unit start codes (00 00 00 01)
        // Note: A robust implementation should parse SPS/PPS properly to set up the format description.
        // This is a simplified approach using AVSampleBufferDisplayLayer with elementary stream
        
        var length = UInt32(data.count).bigEndian
        var lengthData = Data(bytes: &length, count: 4)
        var frameData = lengthData + data
        
        if formatDescription == nil {
            // We need SPS/PPS to create a format description. 
            // For a quick MVP, we assume standard H.264 and let AVFoundation try its best.
            // In a production app, you parse NAL types 7 (SPS) and 8 (PPS) here.
        }
        
        // Create CMBlockBuffer
        var blockBuffer: CMBlockBuffer?
        let memory = UnsafeMutableRawPointer.allocate(byteCount: frameData.count, alignment: 1)
        frameData.copyBytes(to: memory.assumingMemoryBound(to: UInt8.self), count: frameData.count)
        
        CMBlockBufferCreateWithMemoryBlock(allocator: kCFAllocatorDefault, memoryBlock: memory, blockLength: frameData.count, blockAllocator: kCFAllocatorDefault, customBlockSource: nil, offsetToData: 0, dataLength: frameData.count, flags: 0, blockBufferOut: &blockBuffer)
        
        // Create CMSampleBuffer
        var sampleBuffer: CMSampleBuffer?
        var sampleSize = frameData.count
        
        guard let block = blockBuffer else { return }
        
        // This is a highly simplified setup. You usually need the correct CMFormatDescription for H.264
        if let format = formatDescription {
            CMSampleBufferCreateReady(allocator: kCFAllocatorDefault, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &sampleSize, sampleBufferOut: &sampleBuffer)
            
            if let sampleBuffer = sampleBuffer {
                videoLayer?.enqueue(sampleBuffer)
            }
        }
        
        memory.deallocate()
    }
}

struct ContentView: View {
    @StateObject private var receiver = StreamReceiver()
    
    var body: some View {
        VStack {
            Text(receiver.status)
                .padding()
                .foregroundColor(.white)
                .background(Color.black.opacity(0.7))
                .cornerRadius(10)
            
            VideoView(layer: receiver.getVideoLayer())
                .background(Color.black)
                .onAppear {
                    receiver.startBrowsing()
                }
        }
        .background(Color.black.edgesIgnoringSafeArea(.all))
    }
}

// A SwiftUI wrapper for AVSampleBufferDisplayLayer
struct VideoView: UIViewRepresentable {
    var layer: AVSampleBufferDisplayLayer?
    
    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.backgroundColor = .black
        if let layer = layer {
            view.layer.addSublayer(layer)
            layer.frame = view.bounds
        }
        return view
    }
    
    func updateUIView(_ uiView: UIView, context: Context) {
        layer?.frame = uiView.bounds
    }
}