package dev.mikoto2000.rei.toolcontract;

/** The authoritative ledger must permanently fence a delegation before its quota is restored. */
public interface UnissuedDelegationVerifier {
  void closeUnissued(
      String project, String session, String principal, String attempt, String digest);
}
