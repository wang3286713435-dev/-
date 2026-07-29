package com.zhuoyu.delivery.collaboration.session.application;

public record WorkspaceProjectReadAccess(
    WorkspaceAccessContext context,
    boolean archived
) {
}
