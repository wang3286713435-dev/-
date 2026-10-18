package com.zhuoyu.delivery.collaboration.assetaccess.application;

import com.zhuoyu.delivery.collaboration.assetaccess.domain.AssetAccessSession;

public interface LegacyAssetSnapshotGateway {

    AssetAccessSession.LegacyTarget resolveCurrent(Long projectId, Long fileId);
}
