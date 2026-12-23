package dev.mikoto2000.rei.toolcontract;

/** Installation admission is an additional restriction, never an execution grant. */
@FunctionalInterface
public interface DelegationAccess {
  void requireLocal();
}
