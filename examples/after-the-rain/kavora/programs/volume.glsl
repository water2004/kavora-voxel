const float fogLimit = 48.0;

float sliceDistance(float t) {
    return fogLimit * t * t;
}
