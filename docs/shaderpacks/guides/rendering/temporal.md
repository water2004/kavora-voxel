# Validate a temporal pipeline

Use a native-resolution pass-through image first. Then add the [resolve boundary](../../reference/output/reconstruction.md). A native run and an externally reconstructed run should agree about which direction is up and which parts of the scene belong to the foreground.

## A motion test you can read by eye

Display horizontal velocity in red and vertical velocity in green. Give zero velocity a neutral gray value. A static wall under a stationary camera should stay gray through the jitter sequence. Turn right. An object moving left on screen had a previous position farther to the right, so its horizontal displacement is positive. Stop abruptly and verify it returns to gray.

The velocity convention is previous minus current, measured in unjittered render pixels. Compute export values before display scaling. The [camera guide](../../reference/uniforms/camera.md) explains the two integer origins and how to obtain a sky direction with walking enabled.

## Separate two histories

The camera can have a previous transform even when a newly allocated image has no previous contents. Test both `hasPrevious` and the image's `valid` scalar. A publisher that skips a frame can leave an older image with a newer camera. Reset or store a matching transform with that history.

## Test disocclusion

Walk sideways past a post against a bright sky. The newly exposed background cannot reuse the old post color. Reject coordinates outside the previous image, test surface agreement and clamp the accepted history to a local range. When the result trails, visualize the rejection mask. A lower blend weight can hide a bad reprojection without correcting it.

## Include hands and UI

Test a tool in one hand and an empty other hand against dark water. Verify the world has no hole when the hand is hidden. Then inspect foreground alpha and premultiplication. The hand uses a different projection. Keep HUD and display effects out of the unexposed world input. [Lesson 10](../../tutorial/10-hands.md) supplies the completed example.
