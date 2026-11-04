package com.zhuoyu.delivery.shared.contract.nas;

/** Both choices bind an existing admitted NAS directory; neither creates a root directory. */
public enum NasProjectCreationKind {
    EXISTING_FOLDER,
    EMPTY_FOLDER
}
