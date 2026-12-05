package chaldeas.adapters;

/**
 * Callback interface for ACP session streaming updates, lifecycle transitions,
 * intercepted diff proposals, and transport/protocol errors.
 */
public interface AcpEventListener {

    void onChunk(String sessionId, String kind, String text);

    void onStatus(String sessionId, String status, String detail);

    void onDiffProposed(StagedDiffProposal proposal);

    void onError(String sessionId, String message);
}
