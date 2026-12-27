# Blood Aura core-ui consumer R8/ProGuard rules.
#
# The design system is plain Compose code reached through static calls, so it
# needs no keep rules of its own beyond the metadata Compose tooling reads.
-keepattributes *Annotation*
