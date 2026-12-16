package com.jaspersoft.jrsctl.ops.exim;

import com.jaspersoft.jrsctl.jrs.api.Capability;
import com.jaspersoft.jrsctl.jrs.api.Credentials;
import com.jaspersoft.jrsctl.jrs.api.ExportRequest;
import com.jaspersoft.jrsctl.jrs.api.Handles;
import com.jaspersoft.jrsctl.jrs.api.HealthReport;
import com.jaspersoft.jrsctl.jrs.api.ImportRequest;
import com.jaspersoft.jrsctl.jrs.api.JobSummary;
import com.jaspersoft.jrsctl.jrs.api.JrsAdapter;
import com.jaspersoft.jrsctl.jrs.api.KeystoreInfo;
import com.jaspersoft.jrsctl.jrs.api.ServerIdentity;
import com.jaspersoft.jrsctl.jrs.api.Session;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A {@link JrsAdapter} that connects on first use. The run context registers one of these so plans
 * whose steps never talk to the server (a hotfix that only swaps files) run without a reachable
 * server, while export and import steps obtain the real adapter through {@code
 * ctx.service(JrsAdapter.class)} exactly when they need it. Invariants: every call delegates to
 * {@code supplier.get()}, so a memoising supplier connects once and a failing one surfaces its
 * {@link com.jaspersoft.jrsctl.jrs.api.JrsUnreachableException} at the step that needed the server,
 * where it is classified by that step; nothing is cached here. Every method the interface gives a
 * default for is overridden too, so the delegate's own version runs: the cancel-aware download and
 * upload above all, whose defaults ignore the cancel signal (GA review #56).
 */
public final class DeferredJrsAdapter implements JrsAdapter {

  private final Supplier<JrsAdapter> supplier;

  public DeferredJrsAdapter(Supplier<JrsAdapter> supplier) {
    this.supplier = Objects.requireNonNull(supplier, "supplier");
  }

  private JrsAdapter adapter() {
    return supplier.get();
  }

  @Override
  public ServerIdentity identity() {
    return adapter().identity();
  }

  @Override
  public ServerIdentity refreshIdentity() {
    return adapter().refreshIdentity();
  }

  @Override
  public Session login(Credentials credentials) {
    return adapter().login(credentials);
  }

  @Override
  public Handles.ExportHandle startExport(ExportRequest request) {
    return adapter().startExport(request);
  }

  @Override
  public Handles.ExportStatus pollExport(Handles.ExportHandle handle) {
    return adapter().pollExport(handle);
  }

  @Override
  public Path downloadExport(Handles.ExportHandle handle, Path target) {
    return adapter().downloadExport(handle, target);
  }

  @Override
  public Path downloadExport(
      Handles.ExportHandle handle, Path target, java.util.function.BooleanSupplier cancelled) {
    return adapter().downloadExport(handle, target, cancelled);
  }

  @Override
  public Handles.ImportHandle startImport(ImportRequest request, Path archive) {
    return adapter().startImport(request, archive);
  }

  @Override
  public Handles.ImportHandle startImport(
      ImportRequest request, Path archive, java.util.function.BooleanSupplier cancelled) {
    return adapter().startImport(request, archive, cancelled);
  }

  @Override
  public List<String> listJobIds() {
    return adapter().listJobIds();
  }

  @Override
  public Handles.ImportStatus pollImport(Handles.ImportHandle handle) {
    return adapter().pollImport(handle);
  }

  @Override
  public void cancelImport(Handles.ImportHandle handle) {
    adapter().cancelImport(handle);
  }

  @Override
  public KeystoreInfo keystore() {
    return adapter().keystore();
  }

  @Override
  public Set<Capability> capabilities() {
    return adapter().capabilities();
  }

  @Override
  public HealthReport health() {
    return adapter().health();
  }

  @Override
  public List<String> listFolder(String folderUri) {
    return adapter().listFolder(folderUri);
  }

  @Override
  public List<String> listTree(String folderUri) {
    return adapter().listTree(folderUri);
  }

  @Override
  public boolean resourceExists(String uri) {
    return adapter().resourceExists(uri);
  }

  @Override
  public java.util.Optional<Path> downloadResource(String uri, Path target) {
    return adapter().downloadResource(uri, target);
  }

  @Override
  public java.util.Optional<com.jaspersoft.jrsctl.jrs.api.ResourceFields> resourceFields(
      String uri, boolean file) {
    return adapter().resourceFields(uri, file);
  }

  @Override
  public Path runReportToPdf(String reportUri, Path target) {
    return adapter().runReportToPdf(reportUri, target);
  }

  @Override
  public boolean schedulerReachable() {
    return adapter().schedulerReachable();
  }

  @Override
  public void createFolder(String folderUri, String label) {
    adapter().createFolder(folderUri, label);
  }

  @Override
  public void uploadJrxmlReport(String folderUri, String label, Path jrxml) {
    adapter().uploadJrxmlReport(folderUri, label, jrxml);
  }

  @Override
  public void deleteResource(String uri) {
    adapter().deleteResource(uri);
  }

  @Override
  public List<JobSummary> listJobs() {
    return adapter().listJobs();
  }

  @Override
  public void pauseJobs(List<String> ids) {
    adapter().pauseJobs(ids);
  }

  @Override
  public void resumeJobs(List<String> ids) {
    adapter().resumeJobs(ids);
  }

  @Override
  public List<String> listUserIds() {
    return adapter().listUserIds();
  }

  @Override
  public List<String> listRoleNames() {
    return adapter().listRoleNames();
  }

  @Override
  public boolean organizationExists(String id) {
    return adapter().organizationExists(id);
  }
}
