package consulo.msbuild.impl.autoimport;

import consulo.annotation.component.ExtensionImpl;
import consulo.project.Project;
import consulo.project.startup.BackgroundStartupActivity;
import consulo.ui.UIAccess;
import jakarta.annotation.Nonnull;

/**
 * A project opened with a solution has it tracked from the start, as Maven does with its poms. The tracker reloads it
 * only when it changed since the project was saved.
 *
 * @author VISTALL
 * @since 2026-12-02
 */
@ExtensionImpl
public class MSBuildProjectAwareStartupActivity implements BackgroundStartupActivity {
    @Override
    public void runActivity(@Nonnull Project project, @Nonnull UIAccess uiAccess) {
        MSBuildProjectAware.register(project);
    }
}
