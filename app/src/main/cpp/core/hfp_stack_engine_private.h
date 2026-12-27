#pragma once

// HfpStackEngine 私有成员声明片段，由 hfp_stack_engine.h 在类体内 #include。
// 拆分目的：让公开头文件保持在 400 行以内，公开 API 完全不变。
    int stage_;
    int transportFd_;
    int vendorId_;
    int productId_;
    std::mutex nativeScoTransportMutex_;
    std::deque<std::vector<uint8_t>> pendingNativeScoPackets_;
    std::deque<std::string> pendingNativeScoStatuses_;
    bool nativeScoOverflowReported_;
    std::unique_ptr<UsbScoIsoTransport> nativeScoTransport_;

    bool stackInitialized_;
    bool discoverStarted_;
    /** 是否持续搜索：兼容「一轮 inquiry 结束即结束」的固件，结束后自动再起一轮。 */
    bool discoveryWanted_;
    /** 本轮搜索已发现的设备数（用于日志与「搜索中」精准提示）。 */
    int inquiryFoundCount_;
    /** 上一次下发 Inquiry 的时间，用于续扫节流（避免 tick 每 50ms 重复下发）。 */
    int64_t inquiryAttemptMs_;
    /** 当前 Inquiry 模式（0x02 EIR / 0x01 RSSI / 0x00 标准），无果时自动降级轮换。 */
    uint8_t inquiryMode_ = 0x02;
    /** 正在取消旧一轮 Inquiry 并等待完成后立即重开新一轮。 */
    bool inquiryRestartPending_ = false;
    /** 初始化阶段若写入事件掩码失败，记录是否已尝试精简兼容掩码。 */
    bool eventMaskFallbackTried_ = false;
    bool scoRequested_;
    bool scoActive_;
    uint16_t scoHandle_;
    uint8_t scoRetryCount_;
    int64_t scoRetryBackoffUntilMs_;
    size_t scoPacketBytesHint_;
    size_t scoTransportPayloadLimit_;
    std::vector<uint8_t> scoRxLinearBuffer_;
    std::vector<uint8_t> scoTxLinearBuffer_;
    /**
     * 已入队的 SCO TX 包计数。
     *
     * 原实现对「每一个包」都 emitStatus 一条字符串事件，50 包/秒 × 每条 60+ 字符，
     * 经 JNI 转成 Java 对象再走一次 handleHfpEvents，单包耗时被拉到 5~9ms；
     * Java 侧按 20ms 一包节流时就会掉到 35 包/秒（<1x），native 播放队列持续欠载，
     * 听感就是断续和尖锐破音。这里改为每 50 包只报一次状态。
     */
    uint32_t scoTxQueuedPacketCount_;
    bool callActive_;
    bool callSetupActive_;
    int64_t callStateUpdatedMs_;
    int64_t lastClccPollAtMs_;
    int callIndicatorIndex_;
    int callSetupIndicatorIndex_;
    int callIndicatorValue_;
    int callSetupIndicatorValue_;
    bool localOutgoingPending_;
    bool localHangupPending_;
    bool localAnswerPending_;
    bool callEverConnected_;
    bool scoReason19VerifyPending_;
    bool scoReason19ClccSent_;
    int64_t scoReason19VerifySinceMs_;
    bool connectRequestPending_;
    bool inquiryCancelPending_;
    bool initSequenceComplete_;
    uint16_t initCompletionMask_;

    bool isRealtekAdapter_;
    bool realtekFirmwareReady_;
    bool realtekPatchInProgress_;
    bool realtekPatchComplete_;
    uint16_t realtekRomVersion_;
    size_t realtekPatchCursor_;

    std::vector<uint8_t> realtekFirmwareRaw_;
    std::vector<uint8_t> realtekConfigRaw_;
    std::vector<uint8_t> realtekPatchImage_;

    uint16_t aclHandle_;
    uint16_t sdpLocalCid_;
    uint16_t sdpRemoteCid_;
    uint16_t rfcommLocalCid_;
    uint16_t rfcommRemoteCid_;

    uint8_t rfcommChannel_;
    uint8_t l2capIdentifier_;
    uint8_t slcPhase_;
    int64_t slcCmdSentMs_;
    uint8_t slcCmdRetryCount_;

    std::vector<uint16_t> initCommandOrder_;
    size_t initCommandCursor_;
    uint16_t initWaitingOpcode_;
    bool initCommandPending_;
    uint8_t aclConnectRetryCount_;
    bool authCommandPending_;
    bool authComplete_;
    bool encryptionCommandPending_;
    bool encryptionComplete_;
        bool remoteFeatureFlowPending_;
        uint8_t remoteExtLastPage_;
        uint8_t remoteExtMaxPage_;
    bool sdpConnectRequested_;
    bool sdpConfigReqHandled_;
    bool sdpConfigRspOk_;
    bool sdpSearchSent_;
    uint8_t sdpSearchRetryCount_;
    bool rfcommConfigReqHandled_;
    bool rfcommConfigRspOk_;
    bool rfcommSabmSent_;
    uint8_t rfcommSabmRetryCount_;
    bool rfcommMuxEstablished_;
    bool rfcommDlciEstablished_;
    bool rfcommPnNegotiated_;
    bool rfcommMscSent_;
    bool rfcommMscExchanged_;
    bool rfcommReconnectPending_;
    bool rfcommAclRefreshPending_;
    uint8_t rfcommTimeoutRecoveryCount_;
    bool rfcommConnectPendingAfterAuth_;
    int64_t lastTickNowMs_;
    int64_t lastRfcommConnectAttemptMs_;
    uint8_t rfcommDisconnReopenCount_;
    bool rfcommDeferredReopenPending_;

    int64_t lastProgressMs_;
    int64_t stageEnterMs_;

    std::array<uint8_t, 6> targetAddressLe_;
    bool hasTargetAddress_;
    std::string targetMac_;
    std::string pinCode_;
    std::string localName_;
    std::string asciiControlBuffer_;

    std::array<uint8_t, 6> activeAddressLe_;

    bool aclReassemblyActive_;
    uint16_t aclReassemblyCid_;
    uint16_t aclReassemblyExpectedLen_;
    std::vector<uint8_t> aclReassemblyPayload_;

    std::unordered_map<std::string, std::array<uint8_t, 16>> linkKeyDb_;

    std::vector<NativeEvent> queueStackInit();
    std::vector<NativeEvent> queueStandardInitCommands();
    void queueNextInitCommand(std::vector<NativeEvent>& out);
    std::vector<NativeEvent> queueRealtekPatchStart();
    std::vector<NativeEvent> queueRealtekPatchChunk();
    std::vector<NativeEvent> queueCreateAclConnection();
    std::vector<NativeEvent> queueL2capSdpConnect();
    std::vector<NativeEvent> queueL2capRfcommConnect();
    void resetRfcommChannelState(bool resetRecoveryCounters);
    std::vector<NativeEvent> queueSdpServiceSearch(uint16_t cidOverride = 0);
    std::vector<NativeEvent> queueRfcommPnCommand();
    std::vector<NativeEvent> queueRfcommSabm();
    std::vector<NativeEvent> queueRfcommMscCommand();
    void appendSlcAtCommand(
        std::vector<NativeEvent>& out,
        int code,
        const std::string& cmd,
        const std::string& msg
    );
    std::vector<NativeEvent> queueSlcCommands();
    std::vector<NativeEvent> queueSlcCurrentPhaseRetry();
    std::vector<NativeEvent> queueScoConnect();
    std::vector<NativeEvent> drainNativeScoTransportEvents(int64_t nowMs);

    std::vector<NativeEvent> handleHciEvent(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleAclPacket(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleScoPacket(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleAsciiControl(const std::vector<uint8_t>& bytes);
    void enqueueNativeScoPacket(const std::vector<uint8_t>& packet);
    void enqueueNativeScoStatus(const std::string& message);

    /**
     * handleAsciiControl 拆分后的共享上下文：原实现里是函数内的局部快照/标志位，
     * 拆成多个编译单元后通过该结构体在私有方法之间传递，行为完全等价。
     */
    struct AsciiCallContext {
        bool hadCallActive;
        bool hadCallSetup;
        int hadCallValue;
        int hadCallSetupValue;
        bool hadEverConnected;
        bool observedCallSignal;
        bool sawRing;
        bool sawClip;
        bool sawNoCarrier;
        bool sawBusy;
        bool sawAtError;
    };

    void markSlcEstablished(std::vector<NativeEvent>& out);
    void handleSlcResponses(
        std::vector<NativeEvent>& out,
        const std::string& text,
        const std::string& upperText,
        uint8_t slcPhaseBeforeText
    );
    void handleCallIndicators(
        std::vector<NativeEvent>& out,
        const std::string& text,
        const std::string& upperText,
        AsciiCallContext& context
    );
    void handleCallStateTransitions(
        std::vector<NativeEvent>& out,
        const std::string& text,
        const AsciiCallContext& context
    );

    void maybeRequestAuthentication(std::vector<NativeEvent>& out);

    std::vector<NativeEvent> handleHciCommandStatus(const std::vector<uint8_t>& bytes);
    void handleHciCommandStatusCreateConnection(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandStatusRemoteFeatures(
        std::vector<NativeEvent>& out,
        uint8_t status,
        uint16_t opcode
    );
    void handleHciCommandStatusAuthentication(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandStatusEncryption(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandStatusSetupSync(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandStatusAcceptSync(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandStatusRejectSync(std::vector<NativeEvent>& out, uint8_t status);

    std::vector<NativeEvent> handleHciCommandComplete(const std::vector<uint8_t>& bytes);
    bool handleHciCommandCompleteInit(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& bytes,
        uint16_t opcode,
        uint8_t status
    );
    void handleHciCommandCompleteInquiryCancel(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandCompleteCreateConnection(std::vector<NativeEvent>& out, uint8_t status);
    void handleHciCommandCompleteDeleteStoredLinkKey(std::vector<NativeEvent>& out, uint8_t status);

    std::vector<NativeEvent> handleHciConnectionRequest(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciConnectionComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciEncryptionChange(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciSyncConnectionComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciDisconnectionComplete(const std::vector<uint8_t>& bytes);

    std::vector<NativeEvent> handleHciExtendedInquiryResult(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciInquiryResult(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciInquiryComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciRemoteSupportedFeaturesComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciRemoteExtendedFeaturesComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciLinkKeyRequest(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciPinCodeRequest(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciIoCapabilityRequest(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciUserConfirmationRequest(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciLinkKeyNotification(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciAuthComplete(const std::vector<uint8_t>& bytes);
    std::vector<NativeEvent> handleHciSimplePairingComplete(const std::vector<uint8_t>& bytes);

    void maybeSendSdpSearch(std::vector<NativeEvent>& out);

    void handleL2capSignalling(std::vector<NativeEvent>& out, const std::vector<uint8_t>& payload);
    void handleL2capInfoRequest(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint8_t identifier,
        uint16_t sigLen
    );
    void handleL2capConnectionResponse(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint16_t sigLen
    );
    void handleL2capConfigRequest(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint8_t identifier,
        uint16_t sigLen
    );
    void handleL2capConfigResponse(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint16_t sigLen
    );
    void handleL2capDisconnectRequest(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint8_t identifier,
        uint16_t sigLen
    );
    void handleL2capDisconnectResponse(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        size_t sigOffset,
        uint16_t sigLen
    );
    void handleL2capSignallingUnhandled(
        std::vector<NativeEvent>& out,
        uint8_t code,
        uint8_t identifier,
        uint16_t sigLen
    );

    void handleSdpData(std::vector<NativeEvent>& out, const std::vector<uint8_t>& payload);
    void handleRfcommFrames(
        std::vector<NativeEvent>& out,
        const std::vector<uint8_t>& payload,
        uint16_t l2capCid
    );
    void handleRfcommUaFrame(std::vector<NativeEvent>& out, uint8_t dlci, uint8_t targetDlci);
    void handleRfcommSabmFrame(
        std::vector<NativeEvent>& out,
        uint8_t dlci,
        uint8_t targetDlci,
        uint16_t rfcommTxCid
    );
    void handleRfcommDiscFrame(
        std::vector<NativeEvent>& out,
        uint8_t dlci,
        uint8_t targetDlci,
        uint16_t rfcommTxCid
    );
    void handleRfcommUihFrame(
        std::vector<NativeEvent>& out,
        uint8_t dlci,
        uint8_t targetDlci,
        uint8_t control,
        uint16_t rfcommTxCid,
        const std::vector<uint8_t>& info
    );
    void handleRfcommMccFrame(
        std::vector<NativeEvent>& out,
        uint8_t targetDlci,
        uint16_t rfcommTxCid,
        const std::vector<uint8_t>& info
    );
    void handleRfcommDataFrame(
        std::vector<NativeEvent>& out,
        uint8_t control,
        const std::vector<uint8_t>& info
    );
    void handleUnhandledL2capData(
        std::vector<NativeEvent>& out,
        uint16_t l2capCid,
        const std::vector<uint8_t>& payload
    );

    void emitStatus(std::vector<NativeEvent>& out, int stage, const std::string& message, int code = 0) const;
    void emitOutbound(
        std::vector<NativeEvent>& out,
        int type,
        int stage,
        int code,
        const std::vector<uint8_t>& payload,
        const std::string& message
    ) const;

    std::vector<uint8_t> hciCommand(uint16_t opcode, const std::vector<uint8_t>& params) const;
    std::vector<uint8_t> aclL2capPacket(uint16_t handle, uint16_t cid, const std::vector<uint8_t>& payload) const;
    std::vector<uint8_t> l2capConnReqPayload(uint16_t psm, uint16_t srcCid);
    std::vector<uint8_t> l2capConfigReqPayload(uint16_t dstCid) ;
    std::vector<uint8_t> l2capSdpSearchPayload() const;

    std::vector<uint8_t> ascii(const std::string& value) const;

    bool parseMacToLe(const std::string& mac, std::array<uint8_t, 6>& out) const;
    std::string macToString(const std::array<uint8_t, 6>& addrLe) const;
    std::string parseInquiryNameFromEir(const std::vector<uint8_t>& eir) const;
    uint8_t extractRfcommChannelFromSdp(const std::vector<uint8_t>& payload) const;

    std::vector<uint8_t> hciCreateConnectionPayload(const std::array<uint8_t, 6>& bdAddrLe) const;
    std::vector<uint8_t> hciAcceptConnectionPayload(
        const std::array<uint8_t, 6>& bdAddrLe,
        uint8_t role
    ) const;
    std::vector<uint8_t> hciRejectConnectionPayload(
        const std::array<uint8_t, 6>& bdAddrLe,
        uint8_t reason
    ) const;
    std::vector<uint8_t> hciWriteLocalNamePayload(const std::string& localName) const;
    std::vector<uint8_t> hciWriteExtendedInquiryResponsePayload(const std::string& localName) const;
    std::vector<uint8_t> hciPinCodeReplyPayload(const std::array<uint8_t, 6>& bdAddrLe) const;
    std::vector<uint8_t> hciIoCapabilityReplyPayload(const std::array<uint8_t, 6>& bdAddrLe) const;
    std::vector<uint8_t> buildRealtekPatchImage(uint16_t romVersion) const;
