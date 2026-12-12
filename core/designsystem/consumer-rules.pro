# core:designsystem R8 consumer rules
# ModLabIcons references vector drawables directly via R.drawable.ic_modlab_* constants
# (no runtime Resources.getIdentifier reflection), so R8 and resource shrinking safely retain
# only referenced drawables while pruning unused icons.
