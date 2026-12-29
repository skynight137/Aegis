package com.beemdevelopment.aegis.mcp;

/**
 * Asks the user on the phone to approve a get_code request. Implementations
 * block the calling (server) thread until the user decides or the request
 * times out; deny and timeout both refuse the code.
 */
public interface McpApprover {
    enum Decision {
        APPROVED,
        DENIED,
        TIMEOUT
    }

    Decision requestApproval(McpVaultGateway.Account account);
}
