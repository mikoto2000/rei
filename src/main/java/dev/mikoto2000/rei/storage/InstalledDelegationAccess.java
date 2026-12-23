package dev.mikoto2000.rei.storage;

import dev.mikoto2000.rei.toolcontract.DelegationAccess;
import dev.mikoto2000.rei.toolcontract.DelegationProblem;
import java.nio.file.Path;

/** Check the installation on each call, including existing cached clients. */
@org.springframework.stereotype.Component
final class InstalledDelegationAccess implements DelegationAccess {
  private final Path site;

  @org.springframework.beans.factory.annotation.Autowired
  InstalledDelegationAccess(StorageObjectRegistry registry) {
    this(registry.root());
  }

  InstalledDelegationAccess(Path site) {
    this.site = site;
  }

  @Override
  public void requireLocal() {
    if (!DirectCutover.allowed(site, false))
      throw new DelegationProblem(DelegationProblem.Code.EXECUTION_DISABLED);
  }
}
