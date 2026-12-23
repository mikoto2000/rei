package dev.mikoto2000.rei.storage;

public final class OwnerProof {
  public static void closed(StorageDatabase db) {
    org.assertj.core.api.Assertions.assertThat(db.parentBoot().get()).isNull();
  }
}
