package consulo.msbuild.impl.autoimport;

import consulo.disposer.Disposable;
import consulo.disposer.Disposer;
import consulo.document.FileDocumentManager;
import consulo.externalSystem.autoimport.ExternalSystemProjectAware;
import consulo.externalSystem.autoimport.ExternalSystemProjectId;
import consulo.externalSystem.autoimport.ExternalSystemProjectListener;
import consulo.externalSystem.autoimport.ExternalSystemProjectReloadContext;
import consulo.externalSystem.autoimport.ExternalSystemProjectTracker;
import consulo.externalSystem.autoimport.ExternalSystemRefreshStatus;
import consulo.externalSystem.model.ProjectSystemId;
import consulo.localize.LocalizeValue;
import consulo.msbuild.daemon.impl.MSBuildDaemonService;
import consulo.msbuild.icon.MSBuildIconGroup;
import consulo.msbuild.module.extension.MSBuildSolutionModuleExtension;
import consulo.msbuild.solution.model.WProject;
import consulo.project.Project;
import consulo.util.dataholder.Key;
import consulo.virtualFileSystem.VirtualFile;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The solution or the project file of a project, for the tracker of the builds: an edit of the solution or of one of
 * its projects makes the project need a reload, and a reload reads them again with the daemon.
 *
 * @author VISTALL
 * @since 2026-12-02
 */
public final class MSBuildProjectAware implements ExternalSystemProjectAware {
    public static final ProjectSystemId SYSTEM_ID =
        new ProjectSystemId("MSBuild", LocalizeValue.localizeTODO("MSBuild"), MSBuildIconGroup.visualstudio(), MSBuildIconGroup.visualstudio());

    private static final Key<MSBuildProjectAware> REGISTERED = Key.create("MSBuildProjectAware");

    private final Project myProject;
    private final ExternalSystemProjectId myProjectId;
    private final List<ExternalSystemProjectListener> myListeners = new CopyOnWriteArrayList<>();

    private MSBuildProjectAware(Project project) {
        myProject = project;
        myProjectId = new ExternalSystemProjectId(SYSTEM_ID, project.getName());
    }

    /**
     * Makes the tracker follow the solution of the project, once; a project without one is left alone.
     *
     * @return the project-aware which follows the solution; null when the project has no solution
     */
    @Nullable
    public static MSBuildProjectAware register(@Nonnull Project project) {
        if (MSBuildSolutionModuleExtension.getSolutionModuleExtension(project) == null) {
            return null;
        }
        synchronized (REGISTERED) {
            MSBuildProjectAware registered = project.getUserData(REGISTERED);
            if (registered != null) {
                return registered;
            }

            MSBuildProjectAware aware = new MSBuildProjectAware(project);
            project.putUserData(REGISTERED, aware);
            ExternalSystemProjectTracker tracker = ExternalSystemProjectTracker.getInstance(project);
            tracker.register(aware, project);
            tracker.activate(aware.getProjectId());
            return aware;
        }
    }

    /**
     * Reloads the solution through the tracker, which then knows the project is up to date.
     *
     * @return completes when the reload finishes, failed when it fails
     */
    public CompletableFuture<?> reload() {
        CompletableFuture<Object> reloaded = new CompletableFuture<>();
        Disposable subscription = Disposable.newDisposable();
        subscribe(new ExternalSystemProjectListener() {
            @Override
            public void onProjectReloadFinish(@Nonnull ExternalSystemRefreshStatus status) {
                Disposer.dispose(subscription);
                if (status == ExternalSystemRefreshStatus.SUCCESS) {
                    reloaded.complete(null);
                }
                else {
                    reloaded.completeExceptionally(new IllegalStateException("The solution was not reloaded: " + status));
                }
            }
        }, subscription);

        ExternalSystemProjectTracker tracker = ExternalSystemProjectTracker.getInstance(myProject);
        tracker.markDirty(myProjectId);
        tracker.scheduleProjectRefresh();
        return reloaded;
    }

    @Nonnull
    @Override
    public ExternalSystemProjectId getProjectId() {
        return myProjectId;
    }

    @Nonnull
    @Override
    public Set<String> getSettingsFiles() {
        Set<String> files = new LinkedHashSet<>();
        MSBuildSolutionModuleExtension<?> extension = MSBuildSolutionModuleExtension.getSolutionModuleExtension(myProject);
        if (extension == null) {
            return files;
        }

        addPath(files, extension.getSolutionFile());
        addPath(files, extension.getProjectFile());
        for (WProject project : extension.getValidProjects()) {
            addPath(files, project.getVirtualFile());
        }
        return files;
    }

    private static void addPath(Set<String> files, VirtualFile file) {
        if (file != null) {
            files.add(file.getPath());
        }
    }

    @Override
    public void subscribe(@Nonnull ExternalSystemProjectListener listener, @Nonnull Disposable parentDisposable) {
        myListeners.add(listener);
        Disposer.register(parentDisposable, () -> myListeners.remove(listener));
    }

    @Override
    public void reloadProject(@Nonnull ExternalSystemProjectReloadContext context) {
        FileDocumentManager.getInstance().saveAllDocuments();

        myListeners.forEach(ExternalSystemProjectListener::onProjectReloadStart);
        MSBuildDaemonService.getInstance(myProject).forceUpdate()
            .doWhenDone(() -> finish(ExternalSystemRefreshStatus.SUCCESS))
            .doWhenRejected(() -> finish(ExternalSystemRefreshStatus.FAILURE));
    }

    private void finish(ExternalSystemRefreshStatus status) {
        myListeners.forEach(listener -> listener.onProjectReloadFinish(status));
    }

    @Override
    public boolean isDisabledReload(@Nonnull ExternalSystemProjectReloadContext context) {
        return MSBuildSolutionModuleExtension.getSolutionModuleExtension(myProject) == null;
    }
}
