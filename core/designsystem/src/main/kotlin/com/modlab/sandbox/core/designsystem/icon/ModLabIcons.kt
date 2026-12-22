package com.modlab.sandbox.core.designsystem.icon

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource

/**
 * Central ModLab Sandbox icon registry.
 *
 * Combines lightweight `material-icons-core` symbols, pure Kotlin navigation vectors for
 * non-composable destinations, and XML vector drawables under `res/drawable/ic_modlab_*.xml`
 * so the app does not depend on `material-icons-extended`.
 */
object ModLabIcons {
    // -------------------------------------------------------------------------
    // Navigation Bar Icons (non-composable ImageVectors for TopLevelDestination)
    // -------------------------------------------------------------------------
    val NavAppsFilled: ImageVector get() = ModLabNavIcons.AppsFilled
    val NavAppsOutlined: ImageVector get() = ModLabNavIcons.AppsOutlined
    val NavExtensionFilled: ImageVector get() = ModLabNavIcons.ExtensionFilled
    val NavExtensionOutlined: ImageVector get() = ModLabNavIcons.ExtensionOutlined
    val NavMonitorHeartFilled: ImageVector get() = ModLabNavIcons.MonitorHeartFilled
    val NavMonitorHeartOutlined: ImageVector get() = ModLabNavIcons.MonitorHeartOutlined
    val NavSettingsFilled: ImageVector get() = Icons.Filled.Settings
    val NavSettingsOutlined: ImageVector get() = Icons.Outlined.Settings

    // -------------------------------------------------------------------------
    // Core Icons (verified members of material-icons-core, non-composable)
    // -------------------------------------------------------------------------
    val Add: ImageVector get() = Icons.Rounded.Add
    val ArrowBack: ImageVector get() = Icons.AutoMirrored.Rounded.ArrowBack
    val ArrowForward: ImageVector get() = Icons.AutoMirrored.Rounded.ArrowForward
    val Check: ImageVector get() = Icons.Rounded.Check
    val Close: ImageVector get() = Icons.Rounded.Close
    val Delete: ImageVector get() = Icons.Rounded.Delete
    val Edit: ImageVector get() = Icons.Rounded.Edit
    val Info: ImageVector get() = Icons.Rounded.Info
    val KeyboardArrowDown: ImageVector get() = Icons.Rounded.KeyboardArrowDown
    val KeyboardArrowRight: ImageVector get() = Icons.AutoMirrored.Rounded.KeyboardArrowRight
    val KeyboardArrowUp: ImageVector get() = Icons.Rounded.KeyboardArrowUp
    val MoreVert: ImageVector get() = Icons.Rounded.MoreVert
    val PlayArrow: ImageVector get() = Icons.Rounded.PlayArrow
    val Refresh: ImageVector get() = Icons.Rounded.Refresh
    val Search: ImageVector get() = Icons.Rounded.Search
    val Share: ImageVector get() = Icons.Rounded.Share
    val ViewList: ImageVector get() = Icons.AutoMirrored.Rounded.List
    val Warning: ImageVector get() = Icons.Rounded.Warning

    // -------------------------------------------------------------------------
    // Extended Icons (XML Vector Drawables loaded via ImageVector.vectorResource)
    // -------------------------------------------------------------------------
    val AddToHomeScreen: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.AddToHomeScreen)

    val Android: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Android)

    val Apps: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Apps)

    val Article: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Article)

    val Backup: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Backup)

    val Bolt: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Bolt)

    val BrightnessAuto: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.BrightnessAuto)

    val BugReport: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.BugReport)

    val ClearAll: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ClearAll)

    val Code: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Code)

    val ContentCopy: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ContentCopy)

    val DarkMode: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.DarkMode)

    val DataObject: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.DataObject)

    val DeleteOutline: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.DeleteOutline)

    val Description: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Description)

    val Download: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Download)

    val ErrorOutline: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ErrorOutline)

    val ExpandLess: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ExpandLess)

    val ExpandMore: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ExpandMore)

    val Extension: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Extension)

    val FilterList: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.FilterList)

    val FolderCopy: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.FolderCopy)

    val FolderOpen: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.FolderOpen)

    val FolderShared: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.FolderShared)

    val FolderZip: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.FolderZip)

    val HealthAndSafety: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.HealthAndSafety)

    val HourglassEmpty: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.HourglassEmpty)

    val Hub: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Hub)

    val Image: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Image)

    val LightMode: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.LightMode)

    val Memory: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Memory)

    val OpenInNew: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.OpenInNew)

    val Palette: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Palette)

    val PhoneAndroid: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PhoneAndroid)

    val PhotoLibrary: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PhotoLibrary)

    val PlayCircleOutline: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PlayCircleOutline)

    val PowerSettingsNew: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PowerSettingsNew)

    val PrivacyTip: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PrivacyTip)

    val PushPin: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.PushPin)

    val RestartAlt: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.RestartAlt)

    val Restore: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Restore)

    val Security: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Security)

    val Shield: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Shield)

    val Stop: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Stop)

    val Terminal: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Terminal)

    val Tune: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.Tune)

    val VerifiedUser: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.VerifiedUser)

    val ViewModule: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.ViewModule)

    val VisibilityOff: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.VisibilityOff)

    val WarningAmber: ImageVector
        @Composable get() = ImageVector.vectorResource(ModLabIconRes.WarningAmber)
}
