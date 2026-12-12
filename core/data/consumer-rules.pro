# core:data R8 consumer rules
# Keep Room database, generated *_Impl classes, migrations, entities, and DAOs.

-keep class com.modlab.sandbox.core.data.local.ModLabDatabase* { *; }
-keep class com.modlab.sandbox.core.data.local.entity.** { *; }
-keep class com.modlab.sandbox.core.data.local.dao.** { *; }
