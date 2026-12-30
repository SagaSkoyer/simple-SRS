// Copyright: Anki Software, LLC and contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

import AnkiProto
import CAnkiBridge
import Foundation
import SwiftProtobuf

/// Where a method is found in the core.
public struct MethodIndex: Sendable {
    public let service: UInt32
    public let method: UInt32
}

public struct BackendError: LocalizedError, Sendable {
    public let kind: Anki_Backend_BackendError.Kind
    public let message: String

    public var errorDescription: String? { message }

    public init(kind: Anki_Backend_BackendError.Kind, message: String) {
        self.kind = kind
        self.message = message
    }

    public var isInterrupted: Bool { kind == .interrupted }
}

extension Error {
    /// Whether the user cancelled, so there is nothing to report.
    public var isInterrupted: Bool { (self as? BackendError)?.isInterrupted ?? false }
}

/// The core. Its calls block, and may take long, so use `background` from the
/// main thread. It does its own locking, so it can be used from any thread.
public final class Backend: @unchecked Sendable {
    private let pointer: OpaquePointer

    /// - Parameter languages: preferred languages, best first, such as "pt-BR".
    public init(languages: [String]) throws {
        var message = Anki_Backend_BackendInit()
        message.preferredLangs = languages
        let data: Data = try message.serializedData()
        let pointer = data.withUnsafeBytes { buffer in
            anki_backend_open(buffer.bindMemory(to: UInt8.self).baseAddress, buffer.count)
        }
        guard let pointer else {
            throw BackendError(kind: .invalidInput, message: "could not start the core")
        }
        self.pointer = pointer
    }

    deinit {
        anki_backend_free(pointer)
    }

    public func runRaw(service: UInt32, method: UInt32, _ input: Data) throws -> Data {
        try Self.take(
            input.withUnsafeBytes { buffer in
                anki_backend_run(
                    pointer, service, method,
                    buffer.bindMemory(to: UInt8.self).baseAddress, buffer.count)
            })
    }

    func run<Input: Message, Output: Message>(
        service: UInt32, method: UInt32, _ input: Input
    ) throws -> Output {
        let data: Data = try input.serializedData()
        return try Output(serializedBytes: runRaw(service: service, method: method, data))
    }

    /// Saves the RWKV state, so the next start doesn't replay the review log.
    public func saveRwkvState() throws {
        _ = try Self.take(anki_backend_save_rwkv_state(pointer))
    }

    private static func take(_ bytes: AnkiBytes) throws -> Data {
        defer { anki_bytes_free(bytes) }
        let data = bytes.len == 0 ? Data() : Data(bytes: bytes.data, count: bytes.len)
        if bytes.ok {
            return data
        }
        let error = try Anki_Backend_BackendError(serializedBytes: data)
        throw BackendError(kind: error.kind, message: error.message)
    }

    /// Runs `work` away from the main thread, and from Swift's own threads,
    /// of which there are too few to block.
    public func background<Output: Sendable>(
        _ work: @escaping @Sendable (Backend) throws -> Output
    ) async throws -> Output {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async {
                continuation.resume(with: Result { try work(self) })
            }
        }
    }

    public var tr: Tr { Tr(backend: self) }
}
