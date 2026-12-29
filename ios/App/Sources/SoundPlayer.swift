// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AVFoundation

/// Plays the sounds of a card, one after the other.
@MainActor
final class SoundPlayer: NSObject {
    private let folder: URL
    private var queue: [URL] = []
    private var player: AVAudioPlayer?

    init(folder: URL) {
        self.folder = folder
    }

    /// Plays these in place of what is playing.
    func play(_ names: [String]) {
        stop()
        // names come from cards, so make sure they are in the folder
        queue = names.map { folder.appendingPathComponent(($0 as NSString).lastPathComponent) }
        guard !queue.isEmpty else { return }
        let session = AVAudioSession.sharedInstance()
        // heard with the ringer off too, as it was asked for
        try? session.setCategory(.playback, mode: .default, options: .duckOthers)
        try? session.setActive(true)
        playNext()
    }

    func stop() {
        queue = []
        player?.stop()
        player = nil
    }

    private func playNext() {
        player = nil
        while !queue.isEmpty {
            let url = queue.removeFirst()
            if let next = try? AVAudioPlayer(contentsOf: url) {
                next.delegate = self
                if next.play() {
                    player = next
                    return
                }
            }
            print("could not play \(url.lastPathComponent)")
        }
        // let whatever was playing before go on
        try? AVAudioSession.sharedInstance().setActive(
            false, options: .notifyOthersOnDeactivation)
    }
}

extension SoundPlayer: AVAudioPlayerDelegate {
    nonisolated func audioPlayerDidFinishPlaying(_ finished: AVAudioPlayer, successfully: Bool) {
        let id = ObjectIdentifier(finished)
        Task { @MainActor in
            if let player, ObjectIdentifier(player) == id { playNext() }
        }
    }
}
