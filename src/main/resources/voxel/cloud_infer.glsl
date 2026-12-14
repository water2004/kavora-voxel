// SPDX-FileCopyrightText: Copyright (c) 2026 Kavora contributors
// SPDX-License-Identifier: MIT
// VoxelRenderer FP32 implementation of the two Kavora MLPs. Each row
// owns a prediction. Lanes stripe the 96 outputs across vec4 registers.
// No subgroup operations, vendor extensions or FP16 arithmetic.
const int CHUNKS = 24/LANES;
shared vec4 values[ROWS][24];
shared float sums[64];
shared float predictions[ROWS];

void predict(int bank,int tid,vec4 a,vec4 b,vec4 c) {
    int row = tid/LANES, lane = tid%LANES;
    bool valid = row<ROWS;
    vec4 acc[CHUNKS];
    int start = bank*7417;
    if (valid && lane<3) values[row][lane] = lane==0 ? a : lane==1 ? b : c;
    barrier();
    for (int layer=0;layer<4;layer++) {
        int length4 = layer==0 ? 3 : 24; // Last four input features are zero.
        if (valid) {
            for (int j=0;j<CHUNKS;j++) acc[j] = weights[start+lane+j*LANES];
            for (int k=0;k<length4;k++) {
                vec4 v = values[row][k];
                for (int j=0;j<CHUNKS;j++) {
                    int base = start+(4*k+1)*24+lane+j*LANES;
                    acc[j] += v.x*weights[base]+v.y*weights[base+24]
                            +v.z*weights[base+48]+v.w*weights[base+72];
                }
            }
        }
        barrier();
        if (valid) for (int j=0;j<CHUNKS;j++)
            values[row][lane+j*LANES] = max(acc[j],.01*acc[j]);
        barrier();
        start += (layer==0 ? 17 : 97)*24;
    }
    // The scalar head follows one bias, so each group of four weights
    // straddles adjacent vectors.
    if (valid) {
        float s = lane==0 ? weights[start].x : 0.;
        for (int j=0;j<CHUNKS;j++) {
            int i = lane+j*LANES;
            s += dot(values[row][i],vec4(weights[start+i].yzw,weights[start+i+1].x));
        }
        sums[tid] = s;
    }
    barrier();
    if (tid<ROWS) {
        float x = 0.;
        for (int j=0;j<LANES;j++) x += sums[tid*LANES+j];
        predictions[tid] = .25*(max(x,0.)+log(1.+exp(-abs(x))));
    }
    barrier();
}
